package app.mymusic.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.mymusic.MyMusicApp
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
        val container = (ctx.applicationContext as MyMusicApp).container
        // "url": an internet image; "t-ID": the best cover for a song (your MusicBrainz choice, else the album's); else a cover ID.
        val coverId = when {
            id == "url" -> uri.getQueryParameter("u") ?: throw FileNotFoundException()
            id.startsWith("t-") -> kotlinx.coroutines.runBlocking { container.db.library().coverArtFor(id.removePrefix("t-")) }
            else -> id
        }
        val file = coverId?.let { runCatching { container.covers.getBlocking(it) }.getOrNull() }
        if (file != null) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        // Nothing to be had right now (e.g. far from the NAS and never seen): a generated picture, not an empty space.
        val title = if (id.startsWith("t-")) kotlinx.coroutines.runBlocking { container.db.library().tracksByIds(listOf(id.removePrefix("t-"))).firstOrNull() }
            ?.let { it.albumTitle ?: it.title } else null
        return generated(ctx, title)
    }

    private fun generated(ctx: android.content.Context, title: String?): ParcelFileDescriptor {
        val dir = File(ctx.cacheDir, "covers").apply { mkdirs() }
        val f = File(dir, "gen-" + ((title ?: "").hashCode().toUInt()) + ".png")
        if (!f.exists() || f.length() == 0L) f.writeBytes(GeneratedArt.png(title))
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "image/*"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
