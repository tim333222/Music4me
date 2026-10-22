package app.mymusic.musicbrainz

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.mymusic.MyMusicApp
import app.mymusic.core.meta.ReleaseMatcher
import app.mymusic.core.meta.TrackIdentifier
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.db.AlbumCheckEntity
import app.mymusic.data.db.ArtistInfoEntity
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Checks your albums against MusicBrainz and learns where your artists come from (for the DJ's language
 * estimates). Rules that keep it from ever getting stuck:
 *  - one odd album never blocks the rest (it's noted and skipped),
 *  - "busy" answers are retried for the same request after a pause,
 *  - each run works ~8 minutes (Android stops background work at 10) and then continues by itself,
 *  - only a real network problem pauses the whole check (it resumes automatically).
 */
class AlbumCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val container get() = (applicationContext as MyMusicApp).container
    private var lastCall = 0L

    /** MusicBrainz allows one request per second; busy answers are retried up to 3 times. */
    private suspend fun <T> mb(block: () -> T): T {
        var attempt = 0
        while (true) {
            val wait = 1100 - (System.currentTimeMillis() - lastCall)
            if (wait > 0) delay(wait)
            lastCall = System.currentTimeMillis()
            try { return block() } catch (e: MusicBrainz.Busy) {
                if (++attempt >= 3) throw e
                delay(5_000L * attempt)
            }
        }
    }

    private fun isOffline(e: Throwable) = e is UnknownHostException || e is ConnectException || e is SocketTimeoutException || e is javax.net.ssl.SSLException

    private suspend fun status(text: String) = container.settings.updatePrefs { it.copy(mbStatus = text) }
    private fun now() = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

    override suspend fun doWork(): Result {
        if (inputData.getBoolean(KEY_PERIODIC, false) && chainRunning(applicationContext)) return Result.success()
        val started = System.currentTimeMillis()
        val api = MusicBrainz(SubsonicClient.defaultHttp)
        val checks = container.db.checks()
        val infos = container.db.artistInfo()
        val skip = setOf("variousartists", "various", "va", "diverse", "diverseinterpreten", "soundtrack")
        val albums = container.db.library().presentAlbums().filter { a -> a.artistCredit?.let { TextNormalizer.matchKey(it) !in skip } ?: true }
        // Albums the old, stricter matcher didn't recognise get one more chance with the generous one.
        if (container.settings.currentPrefs().mbMatcherVersion < MATCHER_VERSION) {
            checks.clearUnmatched()
            container.settings.updatePrefs { it.copy(mbMatcherVersion = MATCHER_VERSION) }
        }
        val doneAlbums = checks.checkedSince(started - 90 * DAY).toHashSet()
        val knownArtists = infos.knownSince(started - 180 * DAY).toHashSet()
        var learned = false

        suspend fun learnArtist(mbid: String?, name: String) {
            val key = TextNormalizer.matchKey(name)
            if (key.isEmpty() || key in knownArtists) return
            val info = if (mbid != null) mb { api.artist(mbid) } else mb { api.findArtist(name) }
            ArtistInfoEntity(key, info?.mbid, info?.name ?: name, info?.country, info?.type, info?.beginYear,
                info?.tags?.joinToString(", "), System.currentTimeMillis()).also { infos.upsert(it); container.hubSync.recordArtistInfo(it) }
            knownArtists += key
            if (info?.country != null) learned = true
        }

        try {
            // 0) Which albums only have Navidrome's placeholder as cover? (identical image for many albums; fast, local)
            if (System.currentTimeMillis() - container.settings.currentPrefs().coverAuditAtMs > 3 * DAY) {
                setProgress(workDataOf(KEY_PHASE to "Cover", KEY_DONE to 0, KEY_TOTAL to albums.size))
                val missing = CoverAudit.findPlaceholders(container, albums.map { it.id to it.coverArt })
                container.saveMissingCovers(missing)
                missing.chunked(500).forEach { checks.useMbCoverFor(it) }
                container.settings.updatePrefs { it.copy(coverAuditAtMs = System.currentTimeMillis()) }
            }
            // 0b) Albums recognised earlier but without a cover: try the release group once.
            if (!container.settings.currentPrefs().mbGroupCoversDone) {
                for (row in checks.matchedWithoutCover()) {
                    if (System.currentTimeMillis() - started > BUDGET) return continueLater(learned)
                    val group = try { mb { api.releaseGroupOf(row.mbReleaseId!!) } } catch (e: MusicBrainz.Rejected) { null }
                    group?.let { g -> runCatching { api.groupCover(g) }.getOrNull() }?.let { url ->
                        checks.setCover(row.albumId, url)
                        if (row.albumId in container.missingCovers.value) checks.setUseMbCover(row.albumId, true)
                    }
                }
                container.settings.updatePrefs { it.copy(mbGroupCoversDone = true) }
            }
            // 0c) Songs with poor tags ("she's so high tal bachmann", "Unknown Artist"): find title and artist.
            val metaDao = container.db.trackMeta()
            val metaDone = metaDao.checkedSince(started - 180 * DAY).toHashSet()
            val knownKeys = container.db.derived().mainArtistsByPresence().map { TextNormalizer.matchKey(it.displayName) }.toSet()
            val weak = container.db.library().trackBasics()
                .filter { it.id !in metaDone && TrackIdentifier.needsIdentification(it.title, it.artistCredit, it.albumTitle) }
            var identified = 0
            for ((i, t) in weak.withIndex()) {
                if (System.currentTimeMillis() - started > BUDGET) { applyIdentified(identified); return continueLater(learned) }
                setProgress(workDataOf(KEY_PHASE to "Titel", KEY_DONE to i, KEY_TOTAL to weak.size))
                val splits = buildList {
                    if (!ReleaseMatcher.isPlaceholderArtist(t.artistCredit)) add(TrackIdentifier.Split(t.title, t.artistCredit!!))
                    addAll(TrackIdentifier.splits(t.title, knownKeys))
                }.distinct().take(4)
                var found: Pair<TrackIdentifier.Split, TrackIdentifier.Match>? = null
                for (sp in splits) {
                    val list = try { mb { api.searchRecordings(TrackIdentifier.query(sp)) } } catch (e: MusicBrainz.Rejected) { emptyList() }
                    TrackIdentifier.best(sp, t.durationSec, list)?.let { found = sp to it; break }
                }
                val m = found?.second?.candidate
                val metaRow = (app.mymusic.data.db.TrackMetaEntity(
                    trackId = t.id, title = m?.title, artist = m?.artistCredit, album = m?.album?.takeIf { t.albumTitle.isNullOrBlank() || TrackIdentifier.needsIdentification(t.title, t.artistCredit, t.albumTitle) },
                    year = m?.year, mbRecordingId = m?.id, releaseGroupId = m?.releaseGroupId, origTitle = t.title, origArtist = t.artistCredit,
                    confidence = found?.second?.confidence ?: 0.0, checkedAtMs = System.currentTimeMillis(),
                ))
                metaDao.upsert(metaRow)
                container.hubSync.recordMeta(metaRow) // also "nothing found": other devices don't search again
                if (m != null) identified++
            }
            applyIdentified(identified)
            // 1) Albums: release, cover, track count — and the album artists' origin.
            val todo = albums.filter { it.id !in doneAlbums }
            for ((i, a) in todo.withIndex()) {
                if (System.currentTimeMillis() - started > BUDGET) return continueLater(learned)
                setProgress(workDataOf(KEY_PHASE to "Alben", KEY_DONE to albums.size - todo.size + i, KEY_TOTAL to albums.size))
                // Generous but careful: precise queries first, then cleaned titles, title only, finally fuzzy words.
                var best: ReleaseMatcher.Match? = null
                for (q in ReleaseMatcher.queries(a.name, a.artistCredit)) {
                    val found = try { mb { api.searchReleases(q) } } catch (e: MusicBrainz.Rejected) { emptyList() }
                    val m = ReleaseMatcher.match(a.name, a.artistCredit, a.songCount, a.year, found)
                    if (m != null && (best == null || m.confidence > best.confidence)) best = m
                    if (best?.level == ReleaseMatcher.Level.SURE) break
                }
                val c = best?.candidate
                // Cover Art Archive (no rate limit): this edition, otherwise any edition of the album.
                val cover = c?.let { runCatching { api.frontCover(it.id) ?: it.groupId?.let(api::groupCover) }.getOrNull() }
                val row = AlbumCheckEntity(
                    albumId = a.id, mbReleaseId = c?.id, mbTitle = c?.title, mbArtist = c?.artistCredit,
                    mbYear = c?.year, mbTrackCount = c?.trackCount, coverUrl = cover,
                    // score ≥ 1 marks a sure match, below 1 a likely one (shown as "wahrscheinlich")
                    score = best?.let { it.confidence + if (it.level == ReleaseMatcher.Level.SURE) 1.0 else 0.0 } ?: 0.0,
                    checkedAtMs = System.currentTimeMillis(),
                    useMbCover = cover != null && a.id in container.missingCovers.value,
                )
                checks.upsert(row)
                container.hubSync.recordAlbumCheck(row) // every device (and the Mac) gets the result through the hub
                c?.let { api.lastArtistIds[it.id] }?.forEach { (id, name) -> try { learnArtist(id, name) } catch (e: MusicBrainz.Rejected) { } }
                api.lastArtistIds.clear()
            }
            // 2) Artists that are not album artists (singles, features): by name, most present first.
            val artists = container.db.derived().mainArtistsByPresence().filter { TextNormalizer.matchKey(it.displayName) !in knownArtists }
            for ((i, ar) in artists.withIndex()) {
                if (System.currentTimeMillis() - started > BUDGET) return continueLater(learned)
                setProgress(workDataOf(KEY_PHASE to "Künstler", KEY_DONE to i, KEY_TOTAL to artists.size))
                try { learnArtist(null, ar.displayName) } catch (e: MusicBrainz.Rejected) { }
            }
            if (learned) container.brain.catalogChanged()
            status("Fertig ✓ (${now()}) – neue Alben und Künstler werden wöchentlich automatisch geprüft.")
            return Result.success()
        } catch (e: Exception) {
            if (learned) container.brain.catalogChanged()
            val why = when {
                isOffline(e) -> "keine Verbindung zu MusicBrainz"
                e is MusicBrainz.Busy -> "MusicBrainz ist gerade ausgelastet"
                else -> e.message ?: e.javaClass.simpleName
            }
            status("Pausiert (${now()}): $why – geht automatisch weiter, oder tippe auf „Jetzt fortsetzen“.")
            return if (e is IOException || isOffline(e)) Result.retry() else Result.failure()
        }
    }

    /** Puts identified songs into the library right away (artists are re-resolved, the DJ learns the new data). */
    private suspend fun applyIdentified(count: Int) {
        if (count == 0) return
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
    }

    private suspend fun continueLater(learned: Boolean): Result {
        if (learned) container.brain.catalogChanged()
        status("Läuft in Etappen weiter … (${now()})")
        enqueue(applicationContext, manual = false)
        return Result.success()
    }

    companion object {
        const val NAME = "album-check"
        private const val PERIODIC = "album-check-weekly"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_PHASE = "phase"
        private const val KEY_PERIODIC = "periodic"
        private const val DAY = 86_400_000L
        private const val BUDGET = 8 * 60_000L // Android stops background work after 10 minutes
        private const val MATCHER_VERSION = 2

        /** Started by you: runs now (any connection), replacing a paused attempt. Turns on the weekly check. */
        suspend fun startNow(context: Context) {
            val container = (context.applicationContext as MyMusicApp).container
            container.settings.updatePrefs { it.copy(mbAuto = true, mbStatus = "Startet …") }
            val req = OneTimeWorkRequestBuilder<AlbumCheckWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
            schedule(context, true)
        }

        /** Next stage: queued behind the current one, on Wi-Fi. */
        private fun enqueue(context: Context, manual: Boolean) {
            val req = OneTimeWorkRequestBuilder<AlbumCheckWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (manual) NetworkType.CONNECTED else NetworkType.UNMETERED).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 2, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }

        /** Weekly automatic check of new albums and artists (Wi-Fi, enough battery). */
        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(PERIODIC); return }
            val req = PeriodicWorkRequestBuilder<AlbumCheckWorker>(7, TimeUnit.DAYS)
                .setInputData(workDataOf(KEY_PERIODIC to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        private suspend fun chainRunning(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(NAME).first().any { it.state == WorkInfo.State.RUNNING }
    }
}
