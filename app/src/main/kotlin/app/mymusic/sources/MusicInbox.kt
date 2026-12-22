package app.mymusic.sources

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import app.mymusic.data.db.TrackEntity
import app.mymusic.sync.HubLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Adding music works anywhere — like a purchase on the iPhone that's in your library at once.
 * Songs you add are copied onto the phone, read (tags, cover) and are in your library right away, playable
 * offline. They travel to the NAS by themselves as soon as the hub is reachable (at home), and keep the same
 * ID there, so likes, playlists and history stay with them.
 */
class MusicInbox(private val context: Context, private val container: AppContainer) {
    private val dir = File(context.filesDir, "inbox").apply { mkdirs() }
    private val lock = Mutex()

    /** Songs on the phone still waiting for the NAS. */
    val pending = MutableStateFlow(countPending())

    private fun countPending() = dir.listFiles()?.count { it.name.endsWith(".json") } ?: 0

    /** The song file while it is only on the phone (the player uses it directly). */
    fun fileFor(trackId: String): File? = File(dir, "$trackId.json").takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        ?.optString("file")?.let { File(dir, it) }?.takeIf { it.isFile }

    /** Songs from the phone (file picker or a whole folder). */
    suspend fun addUris(uris: List<Uri>): String = withContext(Dispatchers.IO) {
        var added = 0; var known = 0; var skipped = 0
        for (u in uris) {
            val (name, _) = context.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() to (if (c.isNull(1)) -1L else c.getLong(1)) else null
            } ?: ("" to -1L)
            if (name.substringAfterLast('.', "").lowercase() !in app.mymusic.sync.HubSync.AUDIO) { skipped++; continue }
            val tmp = File.createTempFile("add", "." + name.substringAfterLast('.'), context.cacheDir)
            try {
                val ok = context.contentResolver.openInputStream(u)?.use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) }; true } ?: false
                if (!ok) { skipped++; continue }
                when (add(tmp, "Importiert/" + safe(name), null)) { Added.NEW -> added++; Added.KNOWN -> known++; Added.BAD -> skipped++ }
            } finally { tmp.delete() }
        }
        afterAdding()
        listOfNotNull(
            "$added ${if (added == 1) "Song" else "Songs"} in deiner Bibliothek ✓",
            known.takeIf { it > 0 }?.let { "$it schon da" },
            skipped.takeIf { it > 0 }?.let { "$it übersprungen" },
        ).joinToString(" · ") + if (added > 0) (if (container.hub != null) " – gehen aufs NAS, sobald du zu Hause bist." else "") else ""
    }

    enum class Added { NEW, KNOWN, BAD }

    /** One audio file (it is copied; [source] stays untouched). [fallback] fills in missing tags: title, artist, album. */
    suspend fun add(source: File, relPath: String, fallback: Triple<String?, String?, String?>?): Added = lock.withLock {
        withContext(Dispatchers.IO) {
            val id = HubLibrary.idOf(relPath)
            if (container.db.library().tracksByIds(listOf(id)).any { !it.missing }) return@withContext Added.KNOWN
            val header = ByteArray(16).also { h -> source.inputStream().use { it.read(h) } }
            if (!app.mymusic.core.sources.AudioSniff.isAudio(header)) return@withContext Added.BAD
            val ext = relPath.substringAfterLast('.', "mp3").lowercase()
            val stored = File(dir, "$id.$ext")
            source.copyTo(stored, overwrite = true)
            val tags = readTags(stored)
            tags.picture?.let { container.covers.put(id, it) }
            val title = tags.title ?: fallback?.first ?: relPath.substringAfterLast('/').substringBeforeLast('.')
            val artist = tags.artist ?: fallback?.second
            val album = tags.album ?: fallback?.third ?: "Importiert"
            val now = System.currentTimeMillis()
            container.db.library().upsertTracks(listOf(TrackEntity(
                id = id, title = title, artistCredit = artist, albumId = HubLibrary.albumIdFor(relPath, album, tags.albumArtist ?: artist),
                albumTitle = album, albumArtistCredit = tags.albumArtist, artistsJson = null, albumArtistsJson = null,
                contributorsJson = tags.composer?.let { c -> JSONArray().put(JSONObject().put("role", "composer").put("artist", JSONObject().put("name", c))).toString() },
                genresJson = tags.genre?.let { g -> JSONArray(g.split(';', '/').map(String::trim).filter(String::isNotEmpty)).toString() },
                durationSec = tags.durationSec, year = tags.year, bpm = null, trackNumber = tags.track, discNumber = tags.disc, musicBrainzId = null,
                coverArt = if (tags.picture != null) id else null, suffix = ext, bitRate = null, sizeBytes = stored.length(), path = relPath,
                playCount = null, createdAtMs = now, starred = false, userRating = null, contentHash = "inbox:${stored.length()}", syncGeneration = now, missing = false,
            )))
            File(dir, "$id.json").writeText(JSONObject().put("path", relPath).put("file", stored.name).put("at", now).toString())
            pending.value = countPending()
            Added.NEW
        }
    }

    /** After adding: albums, artists and the DJ know the new songs; the upload starts when the hub is reachable. */
    suspend fun afterAdding() {
        HubLibrary(container).rebuildAlbums()
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
        container.refreshTrackPaths()
        InboxUploadWorker.kick(context)
    }

    /** Sends waiting songs to the NAS. Returns how many are still waiting. */
    suspend fun upload(): Int = withContext(Dispatchers.IO) {
        if (container.hub == null) return@withContext countPending()
        for (meta in dir.listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()) {
            val o = runCatching { JSONObject(meta.readText()) }.getOrNull() ?: continue
            val file = File(dir, o.optString("file"))
            val path = o.optString("path")
            if (!file.isFile) { meta.delete(); continue }
            val there = container.hubSync.existing(listOf(path)).isNotEmpty()
            if (!there && !container.hubSync.uploadFile(path, file)) throw java.io.IOException("Hub hat $path nicht angenommen")
            // Kept until the hub's library lists it (then the player streams it like every other song).
            o.put("uploaded", true); meta.writeText(o.toString())
        }
        app.mymusic.sync.HubSyncWorker.kickLater(context)
        cleanup()
        countPending()
    }

    /** Songs the hub's library already lists leave the phone (unless you made them offline anyway). */
    suspend fun cleanup() = withContext(Dispatchers.IO) {
        for (meta in dir.listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()) {
            val o = runCatching { JSONObject(meta.readText()) }.getOrNull() ?: continue
            if (!o.optBoolean("uploaded")) continue
            val id = meta.name.removeSuffix(".json")
            val t = container.db.library().tracksByIds(listOf(id)).firstOrNull()
            if (t != null && t.contentHash?.startsWith("hub:") == true) { File(dir, o.optString("file")).delete(); meta.delete() }
        }
        pending.value = countPending()
    }

    private data class Tags(val title: String?, val artist: String?, val album: String?, val albumArtist: String?, val composer: String?, val genre: String?,
                            val year: Int?, val track: Int?, val disc: Int?, val durationSec: Int?, val picture: ByteArray?)

    private fun readTags(f: File): Tags {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            fun s(k: Int) = r.extractMetadata(k)?.trim()?.takeIf { it.isNotEmpty() }
            fun n(k: Int) = s(k)?.substringBefore('/')?.trim()?.toIntOrNull()
            Tags(s(MediaMetadataRetriever.METADATA_KEY_TITLE), s(MediaMetadataRetriever.METADATA_KEY_ARTIST), s(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                s(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST), s(MediaMetadataRetriever.METADATA_KEY_COMPOSER), s(MediaMetadataRetriever.METADATA_KEY_GENRE),
                s(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull(), n(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                n(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER), s(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { (it / 1000).toInt() },
                runCatching { r.embeddedPicture }.getOrNull())
        } catch (e: Exception) {
            Tags(null, null, null, null, null, null, null, null, null, null, null)
        } finally { runCatching { r.release() } }
    }

    companion object {
        fun safe(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), " ").trim().trim('.').take(150).ifEmpty { "Song" }
    }
}

/** Sends songs added on the go to the NAS — retried until the hub is reachable again. */
class InboxUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MyMusicApp).container
        return try {
            c.inbox.cleanup()
            c.inbox.upload()
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount > 40) Result.success() else Result.retry() // the next sync at home starts it again anyway
        }
    }

    companion object {
        fun kick(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork("inbox-upload", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<InboxUploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES).build())
    }
}
