package app.mymusic.diagnostics

import android.content.Context
import app.mymusic.core.subsonic.Redactor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last crash on the device (never sent anywhere) and shows it on the next start, so the user
 * can copy it. Secrets are redacted before writing.
 */
object CrashReporter {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")
    private fun backgroundFile(ctx: Context) = File(ctx.filesDir, "last_background_error.txt")

    private fun report(app: Context, thread: Thread, error: Throwable) = buildString {
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        appendLine("MyMusic $version · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}")
        appendLine(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.GERMANY).format(Date()) + " · Thread: ${thread.name}")
        appendLine(Redactor.redact(error.stackTraceToString()).take(12_000))
    }

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // A failure in background work (a database list, a network answer) must never take the app down:
            // it is written down (Einstellungen › Info) and that one job stops; music and screens carry on.
            val background = thread !== android.os.Looper.getMainLooper().thread && error is Exception
            if (background) {
                runCatching { backgroundFile(app).writeText(report(app, thread, error)) }
                android.util.Log.e("MyMusic", "Hintergrundfehler abgefangen", error)
                return@setDefaultUncaughtExceptionHandler
            }
            runCatching { file(app).writeText(report(app, thread, error)) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(ctx: Context): String? = file(ctx).takeIf { it.exists() }?.readText()
    /** The last background failure that was caught (the app kept running). */
    fun readBackground(ctx: Context): String? = backgroundFile(ctx).takeIf { it.exists() }?.readText()
    fun clear(ctx: Context) { file(ctx).delete(); backgroundFile(ctx).delete() }
}
