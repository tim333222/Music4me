package app.mymusic.musicbrainz

import app.mymusic.core.meta.AlbumIdentifier
import app.mymusic.data.db.allFull
import app.mymusic.data.db.withProposals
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withLock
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
    private val fast by lazy { FastSources(SubsonicClient.defaultHttp) }
    private val fixer by lazy { CollectionFixer(container) }

    /** MusicBrainz allows one request per second; busy answers are retried up to 3 times. */
    private val mbLock = kotlinx.coroutines.sync.Mutex()

    /** One MusicBrainz request at a time, at most one per second (their rule), also when albums run in parallel. */
    private suspend fun <T> mb(block: () -> T): T = mbLock.withLock { mbUnlocked(block) }

    /** MusicBrainz didn't answer several times in a row: it is left alone for 10 minutes, the fast catalogues carry on. */
    class MbDown : IOException("MusicBrainz antwortet gerade nicht")
    @Volatile private var mbDownUntil = 0L
    /** Albums that needed MusicBrainz while it was down: checked again later, not marked "nicht erkannt". */
    private val deferred = java.util.concurrent.atomic.AtomicInteger(0)

    private suspend fun <T> mbUnlocked(block: () -> T): T {
        var attempt = 0
        while (true) {
            if (System.currentTimeMillis() < mbDownUntil) throw MbDown()
            val wait = 1100 - (System.currentTimeMillis() - lastCall)
            if (wait > 0) delay(wait)
            lastCall = System.currentTimeMillis()
            try { return block() } catch (e: MusicBrainz.Busy) { } catch (e: SocketTimeoutException) { } catch (e: java.io.InterruptedIOException) { }
            if (++attempt >= 3) { mbDownUntil = System.currentTimeMillis() + 10 * 60_000L; throw MbDown() }
            delay(4_000L * attempt)
        }
    }

    private fun isOffline(e: Throwable) = e is UnknownHostException || e is ConnectException || e is SocketTimeoutException || e is javax.net.ssl.SSLException

    private suspend fun status(text: String) = container.settings.updatePrefs { it.copy(mbStatus = text) }
    private fun now() = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

    /** With the progress notification the check may run as long as it needs; without, in 8-minute stages. */
    private var budget = BUDGET
    /** Corrections applied since albums were last rebuilt. */
    @Volatile private var unbuilt = 0
    private var lastNotify = 0L

    private fun foregroundInfo(done: Int, total: Int, album: String?): androidx.work.ForegroundInfo {
        val nm = applicationContext.getSystemService(android.app.NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL, "Sammlung prüfen", android.app.NotificationManager.IMPORTANCE_LOW))
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Sammlung wird geprüft")
            .setContentText(if (total > 0) "$done von $total Alben" + (album?.let { " · $it" } ?: "") else "Startet …")
            .setProgress(total.coerceAtLeast(1), done, total == 0)
            .setOngoing(true).setSilent(true).build()
        return if (android.os.Build.VERSION.SDK_INT >= 29) androidx.work.ForegroundInfo(NOTIFICATION_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else androidx.work.ForegroundInfo(NOTIFICATION_ID, n)
    }

    private suspend fun notify(done: Int, total: Int, album: String?) {
        if (budget == BUDGET || System.currentTimeMillis() - lastNotify < 2000) return
        lastNotify = System.currentTimeMillis()
        runCatching { setForeground(foregroundInfo(done, total, album)) }
    }

    /** Never takes the app down: whatever goes wrong, the check stops quietly and continues later. */
    override suspend fun doWork(): Result = try {
        check()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        android.util.Log.e("AlbumCheck", "Prüfung unterbrochen", e)
        Result.retry()
    }

    /**
     * Step 0, before anything goes online: your whole library on the phone. New songs from the NAS (if it is on),
     * albums rebuilt with today's rules (parts in different folders joined), artists, classical vs. the rest.
     * Done at every manual start and otherwise at most every six hours.
     */
    private suspend fun scanLibrary(manual: Boolean) {
        val p = applicationContext.getSharedPreferences("albums", Context.MODE_PRIVATE)
        if (!manual && System.currentTimeMillis() - p.getLong("scannedAt", 0) < 6 * 60 * 60_000L) return
        setProgress(workDataOf(KEY_PHASE to "Bibliothek", KEY_DONE to 0, KEY_TOTAL to 0))
        if (container.hub != null) kotlinx.coroutines.withTimeoutOrNull(90_000) { runCatching { container.hubSync.syncNow() } }
        runCatching { app.mymusic.sync.HubLibrary(container).rebuildAlbums() }
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        runCatching { container.world.refresh() }
        container.brain.catalogChanged()
        p.edit().putLong("scannedAt", System.currentTimeMillis()).apply()
    }

    private suspend fun check(): Result {
        if (inputData.getBoolean(KEY_PERIODIC, false) && chainRunning(applicationContext)) return Result.success()
        // Started by you: as a foreground job with a notification, so Android doesn't stop it after 10 minutes.
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        if (manual && runCatching { setForeground(foregroundInfo(0, 0, null)) }.isSuccess) budget = 3 * 60 * 60_000L
        val started = System.currentTimeMillis()
        val api = MusicBrainz(SubsonicClient.defaultHttp)
        val checks = container.db.checks()
        val infos = container.db.artistInfo()
        container.world.awaitReady()
        scanLibrary(manual)
        if (container.settings.currentPrefs().mbMatcherVersion < MATCHER_VERSION) {
            checks.clearUnmatched()
            checks.recheckAll() // every album is compared song by song once (cover choices stay)
            // Found but not sure, and not decided by you: the new engine (song vote) gets another go.
            // Automatic corrections that were wrong (a pan-flute or karaoke version, an album by somebody else) are undone first.
            var repaired = 0
            for (c in checks.allFull()) {
                val p = CollectionFixer.decode(c.proposalJson) ?: continue
                if (!p.applied) continue
                val f = p.fix
                val imitation = (AlbumIdentifier.isImitation(f.album) || AlbumIdentifier.isImitation(c.mbTitle) || AlbumIdentifier.isImitation(c.mbArtist) ||
                    f.tracks.count { AlbumIdentifier.isImitation(it.title) } * 2 > f.tracks.size) && !AlbumIdentifier.isImitation(f.oldAlbum)
                val oldArtist = f.oldAlbumArtist?.takeIf { !ReleaseMatcher.isPlaceholderArtist(it) && !it.startsWith("Verschiedene") && !it.startsWith("Various") }
                val otherArtist = oldArtist != null && !container.world.isClassical(c.albumId) &&
                    maxOf(ReleaseMatcher.similarity(oldArtist, f.albumArtist), ReleaseMatcher.similarity(ReleaseMatcher.mainArtist(oldArtist), ReleaseMatcher.mainArtist(f.albumArtist))) < 0.5
                if (imitation || otherArtist) { runCatching { fixer.undo(c.albumId, ignore = false, rebuild = false) }; repaired++ }
            }
            if (repaired > 0) runCatching { fixer.finishBatch() }
            // Single songs that were "identified" as a pan-flute/karaoke version: back to your files (restored from the hub).
            val badSongs = container.db.trackMeta().matched().filter { m ->
                listOf(m.title, m.artist, m.album).any { AlbumIdentifier.isImitation(it) }
            }
            if (badSongs.isNotEmpty()) {
                container.db.trackMeta().delete(badSongs.map { it.trackId })
                badSongs.forEach { container.hubSync.record("meta", container.hubIdOf(it.trackId), null) }
                container.hubSync.refetchAll()
                repaired += badSongs.size
            }
            if (repaired > 0) android.util.Log.i("AlbumCheck", "$repaired falsche Korrekturen rückgängig gemacht")
            // The whole collection once more with today's rules (joined albums, song vote, classical, no covers): everything but what you ignored.
            checks.allFull().forEach { c ->
                val p = CollectionFixer.decode(c.proposalJson)
                if (p?.ignored != true) checks.upsert(c.copy(checkedAtMs = 0))
            }
            container.settings.updatePrefs { it.copy(mbMatcherVersion = MATCHER_VERSION) }
        }
        // The albums as they are now (after the library scan and any repairs). Compilations too: the song-by-song
        // comparison recognises them safely (the artist list below still skips "Various").
        val albums = container.db.library().presentAlbums()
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
            // 1) Albums, song by song: up to three candidate releases are opened and their track lists compared
            //    with your songs (titles, lengths, positions). Only a checked match becomes a correction.
            val todo = albums.filter { it.id !in doneAlbums }
            val autoApply = container.settings.currentPrefs().mbAutoApply
            var applied = 0
            // Four albums at a time: the fast catalogues answer in parallel, MusicBrainz requests queue up (one per second).
            val doneCount = java.util.concurrent.atomic.AtomicInteger(albums.size - todo.size)
            for (batch in todo.chunked(4)) {
                if (System.currentTimeMillis() - started > budget) {
                    if (unbuilt > 0) runCatching { fixer.finishBatch() }
                    if (applied > 0) status("$applied Alben korrigiert …"); return continueLater(learned)
                }
                kotlinx.coroutines.coroutineScope {
                    batch.map { a ->
                        async {
                            val old = checks.get(a.id)
                            val prior = CollectionFixer.decode(old?.proposalJson)
                            // Ignored by you: never touched again.
                            if (prior?.ignored == true) { doneCount.incrementAndGet(); return@async }
                            val tracks = container.db.library().albumTracksOnce(a.id).filter { !it.missing }
                            // Joined into another album meanwhile (a correction made two parts one): nothing to do here.
                            if (tracks.isEmpty()) { doneCount.incrementAndGet(); return@async }
                            // Hundreds of songs under one album name is a folder, not an album: nothing to look up.
                            if (tracks.size > 300) { doneCount.incrementAndGet(); return@async }
                            val out = try { fixer.identify(a, tracks) }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (e: Exception) { null }
                            val found = out?.best
                            if (out == null || (found == null && out.incomplete)) { deferred.incrementAndGet(); doneCount.incrementAndGet(); return@async } // a service was down: next round
                            suspend fun keepOld() { old?.let { checks.upsert(it.copy(checkedAtMs = System.currentTimeMillis())) } }
                            when {
                                // "Nothing found" never replaces an earlier find.
                                found == null && old?.mbReleaseId != null -> keepOld()
                                // Already corrected: only a sure find with something left to fix replaces it (keeping the way back to your files).
                                prior?.applied == true && (found == null || !found.sure || found.fix.changeCount == 0) -> keepOld()
                                else -> {
                                    val cover = found?.let { f -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fixer.coverFor(f) } }
                                    fixer.store(a, found, cover, old)
                                    // Classical is applied by itself only when every movement found its place for sure.
                                    val safe = found != null && found.sure && found.fix.changeCount > 0 &&
                                        (!container.world.isClassical(a.id) || (found.result.pairs.size == tracks.size && found.combined >= 0.9))
                                    // Rebuilding albums after every single correction would cost seconds each time: once per batch below.
                                    if (autoApply && safe && fixer.apply(a.id, rebuild = false) > 0) synchronized(this@AlbumCheckWorker) { applied++; unbuilt++ }
                                }
                            }
                            val n = doneCount.incrementAndGet()
                            setProgress(workDataOf(KEY_PHASE to "Alben", KEY_DONE to n, KEY_TOTAL to albums.size))
                            notify(n, albums.size, a.name)
                        }
                    }.awaitAll()
                    if (unbuilt >= 25) { runCatching { fixer.finishBatch() }; unbuilt = 0 }
                }
                if (unbuilt > 0) { runCatching { fixer.finishBatch() }; unbuilt = 0 }
                generateSequence { CollectionFixer.seenArtists.poll() }.toList().distinct()
                    .forEach { (id, name) -> try { learnArtist(id, name) } catch (e: MusicBrainz.Rejected) { } catch (e: MbDown) { } }
            }
            // 0b) Albums recognised earlier but without a cover: try the release group once.
            if (!container.settings.currentPrefs().mbGroupCoversDone) {
                for (row in checks.matchedWithoutCover().filter { MusicBrainz.isMusicBrainz(it.mbReleaseId) }) {
                    if (System.currentTimeMillis() - started > budget) return continueLater(learned)
                    val group = try { mb { api.releaseGroupOf(row.mbReleaseId!!) } } catch (e: MusicBrainz.Rejected) { null } catch (e: MbDown) { break }
                    group?.let { g -> runCatching { api.groupCover(g) }.getOrNull() }?.let { url ->
                        checks.setCover(row.albumId, url)
                        if (row.albumId in container.missingCovers.value) checks.setUseMbCover(row.albumId, true)
                    }
                }
                if (System.currentTimeMillis() >= mbDownUntil) container.settings.updatePrefs { it.copy(mbGroupCoversDone = true) }
            }
            // 0c) Songs with poor tags ("she's so high tal bachmann", "Unknown Artist"): find title and artist.
            val metaDao = container.db.trackMeta()
            val metaDone = metaDao.checkedSince(started - 180 * DAY).toHashSet()
            val knownKeys = container.db.derived().mainArtistsByPresence().map { TextNormalizer.matchKey(it.displayName) }.toSet()
            val weak = container.db.library().trackBasics()
                .filter { it.id !in metaDone && TrackIdentifier.needsIdentification(it.title, it.artistCredit, it.albumTitle) }
            var identified = 0
            for ((i, t) in weak.withIndex()) {
                if (System.currentTimeMillis() - started > budget) { applyIdentified(identified); return continueLater(learned) }
                setProgress(workDataOf(KEY_PHASE to "Titel", KEY_DONE to i, KEY_TOTAL to weak.size))
                val splits = buildList {
                    if (!ReleaseMatcher.isPlaceholderArtist(t.artistCredit)) add(TrackIdentifier.Split(t.title, t.artistCredit!!))
                    addAll(TrackIdentifier.splits(t.title, knownKeys))
                }.distinct().take(4)
                var found: Pair<TrackIdentifier.Split, TrackIdentifier.Match>? = null
                // Deezer first (fast, no queue), MusicBrainz only when Deezer knows nothing.
                for (sp in splits) {
                    val list = try { fast.deezerTracks(sp.title, sp.artist) } catch (e: Exception) { emptyList() }
                    TrackIdentifier.best(sp, t.durationSec, list)?.let { found = sp to it; break }
                }
                var mbMissed = false
                if (found == null) for (sp in splits) {
                    val list = try { mb { api.searchRecordings(TrackIdentifier.query(sp)) } } catch (e: MusicBrainz.Rejected) { emptyList() } catch (e: MbDown) { mbMissed = true; break }
                    TrackIdentifier.best(sp, t.durationSec, list)?.let { found = sp to it; break }
                }
                if (found == null && mbMissed) continue // asked again next time, not "nothing found"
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
            // 2) Artists that are not album artists (singles, features): by name, most present first.
            val artists = container.db.derived().mainArtistsByPresence().filter { TextNormalizer.matchKey(it.displayName) !in knownArtists }
            for ((i, ar) in artists.withIndex()) {
                if (System.currentTimeMillis() - started > budget) return continueLater(learned)
                setProgress(workDataOf(KEY_PHASE to "Künstler", KEY_DONE to i, KEY_TOTAL to artists.size))
                try { learnArtist(null, ar.displayName) } catch (e: MusicBrainz.Rejected) { } catch (e: MbDown) { break }
            }
            if (learned) container.brain.catalogChanged()
            if (deferred.get() > 0 || System.currentTimeMillis() < mbDownUntil) {
                status("Fertig bis auf ${deferred.get()} Alben (${now()}) – MusicBrainz war zeitweise nicht erreichbar, die prüfe ich in 30 Minuten nach.")
                retryIn(applicationContext, 30)
            } else status("Fertig ✓ (${now()}) – neue Alben und Künstler werden wöchentlich automatisch geprüft.")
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
        private const val KEY_MANUAL = "manual"

        /** One more round later (for albums MusicBrainz couldn't answer). */
        fun retryIn(context: Context, minutes: Long) = WorkManager.getInstance(context).enqueueUniqueWork("$NAME-later", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AlbumCheckWorker>().setInitialDelay(minutes, java.util.concurrent.TimeUnit.MINUTES)
                .setConstraints(app.mymusic.sync.NetPolicy.constraints()).build())

        /** The network rule changed: move waiting (not running) automatic stages onto it. */
        fun requeue(context: Context) {
            val wm = WorkManager.getInstance(context)
            fun waiting(name: String) = runCatching { wm.getWorkInfosForUniqueWork(name).get() }.getOrNull().orEmpty()
            val later = waiting("$NAME-later")
            if (later.any { it.state == androidx.work.WorkInfo.State.ENQUEUED }) retryIn(context, 1)
            val main = waiting(NAME)
            if (main.isNotEmpty() && main.none { it.state == androidx.work.WorkInfo.State.RUNNING } && main.any { it.state == androidx.work.WorkInfo.State.ENQUEUED })
                WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AlbumCheckWorker>()
                    .setConstraints(app.mymusic.sync.NetPolicy.constraints()).build())
            val p = (context.applicationContext as MyMusicApp).container.prefs
            schedule(context, p.mbAuto)
        }
        private const val CHANNEL = "collection-check"
        private const val NOTIFICATION_ID = 4711
        private const val DAY = 86_400_000L
        private const val BUDGET = 8 * 60_000L // Android stops background work after 10 minutes
        const val MATCHER_VERSION = 8

        /** Started by you: runs now (any connection), replacing a paused attempt. Turns on the weekly check. */
        suspend fun startNow(context: Context) {
            val container = (context.applicationContext as MyMusicApp).container
            container.settings.updatePrefs { it.copy(mbAuto = true, mbStatus = "Startet …") }
            val req = OneTimeWorkRequestBuilder<AlbumCheckWorker>()
                .setInputData(workDataOf(KEY_MANUAL to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
            schedule(context, true)
        }

        /** Next stage: queued behind the current one (automatic runs follow the Wi-Fi/mobile-data rule). */
        private fun enqueue(context: Context, manual: Boolean) {
            val req = OneTimeWorkRequestBuilder<AlbumCheckWorker>()
                .setConstraints(if (manual) Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build() else app.mymusic.sync.NetPolicy.constraints())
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
                .setConstraints(app.mymusic.sync.NetPolicy.constraints(batteryNotLow = true))
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        private suspend fun chainRunning(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(NAME).first().any { it.state == WorkInfo.State.RUNNING }
    }
}
