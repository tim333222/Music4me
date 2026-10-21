package app.mymusic.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import app.mymusic.AppContainer
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Loads cover art for notification/lock screen through the app's own authenticated client. */
@OptIn(UnstableApi::class)
class CoverBitmapLoader(private val container: AppContainer, private val context: android.content.Context) : BitmapLoader {
    private val executor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = executor.submit(Callable {
        BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Unreadable image")
    })

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = executor.submit(Callable {
        if (uri.scheme == "content") {
            return@Callable context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: throw IOException("Unreadable image")
        }
        val url = container.resolve(uri) ?: throw IOException("No server configured")
        val config = container.config()
        (config?.let(container::http) ?: app.mymusic.subsonic.SubsonicClient.defaultHttp).newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val bytes = r.body.bytes()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("Unreadable image")
        }
    })
}
