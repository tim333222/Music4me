package app.mymusic.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Updates straight from GitHub: every successful build is published as a release ("build-123" with the APK).
 * The app compares that number with its own build, downloads the APK and hands it to Android's installer.
 * Needs the repository to be public (releases of private repositories aren't downloadable without a login).
 */
class Updater(private val context: Context) {
    data class Update(val build: Int, val url: String, val notes: String)
    class NotPublic : IOException("Das Repository ist noch privat – Updates gibt es, sobald es öffentlich ist.")

    val available = MutableStateFlow<Update?>(null)
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    private fun info(): android.content.pm.PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
        else @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0)

    val currentBuild: Long get() = runCatching { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info()) }.getOrDefault(0L)
    val currentVersion: String get() = runCatching { info().versionName }.getOrNull() ?: "?"

    /** Asks GitHub for the newest build. Null = this app is up to date. */
    suspend fun check(): Update? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest").header("Accept", "application/vnd.github+json").build()
        val u = SubsonicClient.defaultHttp.newCall(req).execute().use { r ->
            if (r.code == 404) throw NotPublic()
            if (!r.isSuccessful) throw IOException("GitHub antwortet mit HTTP ${r.code}")
            val o = JSONObject(r.body.string())
            val build = o.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return@use null
            val assets = o.optJSONArray("assets")
            val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
                ?: return@use null
            Update(build, apk.optString("browser_download_url"), o.optString("body").take(600)).takeIf { it.build > currentBuild }
        }
        prefs.edit().putLong("checkedAt", System.currentTimeMillis()).apply()
        available.value = u
        u
    }

    /** At most once a day, quietly (no error if offline or still private). */
    suspend fun checkDaily(): Update? {
        if (System.currentTimeMillis() - prefs.getLong("checkedAt", 0) < 20 * 3_600_000L) return available.value
        return runCatching { check() }.getOrNull()
    }

    /** Downloads the APK (into the app's cache, replaced on every update). */
    suspend fun download(u: Update, progress: (Int) -> Unit = {}): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, "MyMusic-${u.build}.apk")
        SubsonicClient.defaultHttp.newCall(Request.Builder().url(u.url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Download fehlgeschlagen (HTTP ${r.code})")
            val total = r.body.contentLength()
            var done = 0L
            file.outputStream().use { out ->
                r.body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; if (total > 0) progress((done * 100 / total).toInt()) }
                }
            }
        }
        file
    }

    /**
     * Hands the APK to Android's installer. The first time Android asks once whether MyMusic may install updates
     * (returns false then — try again after allowing it).
     */
    fun install(file: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    companion object { const val REPO = "tim333222/Music4me" }
}
