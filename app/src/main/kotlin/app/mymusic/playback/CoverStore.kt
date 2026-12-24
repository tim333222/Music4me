package app.mymusic.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.mymusic.AppContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Every cover lives here once, on the phone itself — like the artwork in Apple Music. One file per cover
 * (not per size), at most [MAX_PX] pixels, so the big player, the lock screen, the car and the small lists
 * all show the same picture, also far away from home where the NAS isn't reachable.
 * Covers are fetched once (from the hub or the internet) and in advance after each sync.
 */
class CoverStore(context: Context, private val container: AppContainer) {
    private val dir = File(context.filesDir, "artwork").apply { mkdirs() }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<File?>>()
    private val gate = Semaphore(4)
    /** Covers that just failed (NAS away): not asked again for a minute, so lists stay smooth. */
    private val failedAt = ConcurrentHashMap<String, Long>()

    fun file(id: String): File = File(dir, name(id))

    /** The stored cover, if it's already here (cheap: one file check). */
    fun present(id: String): File? = file(id).takeIf { it.length() > 0 }

    /** The cover as a file — fetched now if needed. Null when it can't be had right now (offline, no cover). */
    suspend fun get(id: String): File? {
        present(id)?.let { return it }
        if ((failedAt[id] ?: 0L) > System.currentTimeMillis() - 60_000) return null
        val mine = CompletableDeferred<File?>()
        val running = inFlight.putIfAbsent(id, mine)
        if (running != null) return running.await()
        val result = try { gate.withPermit { withContext(Dispatchers.IO) { download(id) } } } catch (e: Exception) { null }
        if (result == null) failedAt[id] = System.currentTimeMillis() else failedAt.remove(id)
        mine.complete(result)
        inFlight.remove(id)
        return result
    }

    /** Blocking variant for the content provider (lock screen, car). */
    fun getBlocking(id: String): File? = present(id) ?: kotlinx.coroutines.runBlocking { get(id) }

    /** Stores a picture we already have (e.g. the cover inside a song you just added). */
    fun put(id: String, bytes: ByteArray) {
        val out = runCatching { shrink(bytes) }.getOrNull() ?: return
        val target = file(id); val tmp = File(dir, target.name + ".tmp")
        tmp.writeBytes(out); if (!tmp.renameTo(target)) tmp.delete()
        failedAt.remove(id)
    }

    /** Forget covers that changed on the NAS (they are fetched again when needed). */
    fun invalidate(ids: Collection<String>) { ids.forEach { file(it).delete(); failedAt.remove(it) } }

    /** Fetches all covers that aren't here yet (after a sync at home). Returns how many were added. */
    suspend fun prefetch(ids: Collection<String>, budgetMs: Long): Int = coroutineScope {
        val started = System.currentTimeMillis()
        val todo = ids.distinct().filter { present(it) == null }
        todo.chunked(16).sumOf { chunk ->
            if (System.currentTimeMillis() - started > budgetMs) 0
            else chunk.map { id -> async { if (get(id) != null) 1 else 0 } }.awaitAll().sum()
        }
    }

    private var writes = 0
    /** Podcast and radio pictures add up over time: the oldest go first above 12 000 pictures. */
    private fun prune() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size > 12_000) files.sortedBy { it.lastModified() }.take(files.size - 10_000).forEach { it.delete() }
    }

    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L
    fun count(): Int = dir.listFiles()?.size ?: 0
    fun clear() { dir.listFiles()?.forEach { it.delete() }; failedAt.clear() }

    private fun download(id: String): File? {
        val isUrl = id.startsWith("https://") || id.startsWith("http://")
        val url = if (isUrl) app.mymusic.core.sources.SourceSafety.normalizeUrl(id, allowHttp = true) ?: return null
            else container.resolve(AppContainer.coverUri(id, MAX_PX))?.let { if (container.hub != null) "$it&size=$MAX_PX" else it } ?: return null
        val client = if (isUrl) app.mymusic.subsonic.SubsonicClient.defaultHttp
            else container.config()?.let(container::http) ?: app.mymusic.subsonic.SubsonicClient.defaultHttp
        val bytes = client.newCall(Request.Builder().url(url).header("User-Agent", "MyMusic/1.0 ( https://github.com/tim333222/Music4me )").build()).execute().use { r ->
            if (!r.isSuccessful) return null
            val src = r.body.source()
            if (src.request(MAX_BYTES)) return null // more than 20 MB is no cover
            src.readByteArray()
        }
        val out = shrink(bytes) ?: return null
        val target = file(id)
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeBytes(out)
        if (!tmp.renameTo(target)) { tmp.delete(); return null }
        if (++writes % 100 == 0) prune()
        return target
    }

    companion object {
        const val MAX_PX = 900
        private const val MAX_BYTES = 20L * 1024 * 1024

        private fun name(id: String): String {
            val h = MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
            return "$h.img"
        }

        /** Checks it really is a picture and keeps it at most [MAX_PX] (an original can be 3000 px and 5 MB). */
        fun shrink(bytes: ByteArray): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth; val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            if (maxOf(w, h) <= MAX_PX && bytes.size <= 400_000) return bytes
            var sample = 1
            while (maxOf(w, h) / (sample * 2) >= MAX_PX) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val f = MAX_PX.toFloat() / maxOf(bmp.width, bmp.height)
            val scaled = if (f < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true) else bmp
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            return out.toByteArray()
        }

        /** A bitmap small enough for notifications and the car (decoded with sampling, never the full original). */
        fun decodeForSystem(file: File, maxPx: Int = 640): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
            return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}

/** Fills the cover store after a sync at home (Wi-Fi), so covers are there everywhere later. */
class CoverPrefetchWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as app.mymusic.MyMusicApp).container
        val ids = c.db.library().allCoverIds() + c.db.checks().chosenCoverUrls()
        c.covers.prefetch(ids, budgetMs = 8 * 60_000L)
        return Result.success()
    }

    companion object {
        fun start(context: Context, replace: Boolean = false) = androidx.work.WorkManager.getInstance(context).enqueueUniqueWork("cover-prefetch",
            if (replace) androidx.work.ExistingWorkPolicy.REPLACE else androidx.work.ExistingWorkPolicy.KEEP,
            androidx.work.OneTimeWorkRequestBuilder<CoverPrefetchWorker>()
                .setConstraints(app.mymusic.sync.NetPolicy.constraints()).build())
    }
}
