package app.mymusic.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves cover art as content://app.mymusic.covers/ID?size=N to other processes (Android Auto, system UI).
 * Images are fetched with the app's own authenticated client and cached on disk, so the car shows covers
 * offline too. Only cover images are reachable here — no credentials or library data.
 */
class CoverProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException()
        val id = uri.lastPathSegment ?: throw FileNotFoundException()
        if (id == "url") return openUrl(ctx, uri.getQueryParameter("u") ?: throw FileNotFoundException())
        val size = uri.getQueryParameter("size")?.toIntOrNull()?.coerceIn(64, 1200) ?: 600
        val dir = File(ctx.cacheDir, "covers").apply { mkdirs() }
        val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val file = File(dir, "$safe-$size.img")
        if (!file.exists() || file.length() == 0L) {
            val container = (ctx.applicationContext as MyMusicApp).container
            val config = container.config()
            val url = container.resolve(AppContainer.coverUri(id, size)) ?: throw FileNotFoundException()
            (config?.let(container::http) ?: app.mymusic.subsonic.SubsonicClient.defaultHttp).newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw FileNotFoundException("HTTP ${r.code}")
                val tmp = File(dir, "$safe-$size.tmp")
                tmp.outputStream().use { out -> r.body.byteStream().copyTo(out) }
                tmp.renameTo(file)
            }
            prune(dir)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** Internet images (checked: http(s) only, image types only, max. 10 MB), cached like server covers. */
    private fun openUrl(ctx: android.content.Context, raw: String): ParcelFileDescriptor {
        val url = app.mymusic.core.sources.SourceSafety.normalizeUrl(raw, allowHttp = true) ?: throw FileNotFoundException("bad url")
        val dir = File(ctx.cacheDir, "covers").apply { mkdirs() }
        val name = java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(dir, "u-$name.img")
        if (!file.exists() || file.length() == 0L) {
            app.mymusic.subsonic.SubsonicClient.defaultHttp.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful || r.header("Content-Type")?.startsWith("image/") != true) throw FileNotFoundException("not an image")
                val src = r.body.source()
                if (src.request(10L * 1024 * 1024)) throw FileNotFoundException("too large")
                val tmp = File(dir, "u-$name.tmp")
                tmp.outputStream().use { out -> out.write(src.readByteArray()) }
                tmp.renameTo(file)
            }
            prune(dir)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** Keeps the cache bounded (oldest files go first). */
    private fun prune(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= 3000) return
        files.sortedBy { it.lastModified() }.take(files.size - 2500).forEach { it.delete() }
    }

    override fun getType(uri: Uri): String = "image/*"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
