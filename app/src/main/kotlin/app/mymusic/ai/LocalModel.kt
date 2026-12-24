package app.mymusic.ai

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The on-device language model: Qwen3 1.7B (Apache 2.0, freely downloadable, speaks German), ~1 GB.
 * Downloaded once via Android's own download service (resumes after interruptions, Wi-Fi or – if you choose – mobile data, never roaming, shows a
 * notification), kept in the app's storage, removed again with one tap.
 */
class LocalModel(private val context: Context) {
    sealed interface State {
        data object Missing : State
        data class Downloading(val done: Long, val total: Long, val waitingForWifi: Boolean = false) : State
        data object Ready : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Missing)
    val state: StateFlow<State> = _state

    private val dir get() = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
    val file: File get() = File(dir, FILE_NAME)
    private val dm get() = context.getSystemService(DownloadManager::class.java)
    private val prefs get() = context.getSharedPreferences("local_model", Context.MODE_PRIVATE)

    val isReady: Boolean get() = file.isFile && file.length() >= MIN_BYTES

    /**
     * Starts the download (the system keeps going if the app is closed). [mobile]: also over mobile data,
     * never while roaming; otherwise Wi-Fi only. A running download is replaced (e.g. to switch to mobile data).
     */
    fun download(mobile: Boolean) {
        if (isReady) { _state.value = State.Ready; return }
        prefs.getLong("id", -1).takeIf { it >= 0 }?.let { runCatching { dm.remove(it) } }
        dir.mkdirs()
        file.delete()
        val req = DownloadManager.Request(Uri.parse(URL))
            .setTitle("MyMusic: KI-Modell")
            .setDescription("Qwen3 1.7B – für den DJ auf dem Handy (einmalig, ca. 1 GB)")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(mobile)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(context, "models", FILE_NAME)
        prefs.edit().putLong("id", dm.enqueue(req)).apply()
        _state.value = State.Downloading(0, EXPECTED_BYTES)
    }

    fun cancel() {
        prefs.getLong("id", -1).takeIf { it >= 0 }?.let { dm.remove(it) }
        prefs.edit().remove("id").apply()
        file.delete()
        _state.value = State.Missing
    }

    fun delete() = cancel()

    /** Follows a running download until it finishes (call from a coroutine while the settings are visible). */
    suspend fun watch() = withContext(Dispatchers.IO) {
        while (true) {
            if (isReady && prefs.getLong("id", -1) < 0) { _state.value = State.Ready; return@withContext }
            val id = prefs.getLong("id", -1)
            if (id < 0) { _state.value = if (isReady) State.Ready else State.Missing; return@withContext }
            val c = dm.query(DownloadManager.Query().setFilterById(id))
            if (c == null || !c.moveToFirst()) { c?.close(); prefs.edit().remove("id").apply(); continue }
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).takeIf { it > 0 } ?: EXPECTED_BYTES
            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            c.close()
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    prefs.edit().remove("id").apply()
                    _state.value = if (isReady) State.Ready else State.Failed("Datei unvollständig – bitte erneut laden")
                    return@withContext
                }
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove("id").apply(); file.delete()
                    _state.value = State.Failed(if (reason == DownloadManager.ERROR_INSUFFICIENT_SPACE) "Zu wenig Speicherplatz (ca. 1 GB nötig)" else "Download fehlgeschlagen (Code $reason)")
                    return@withContext
                }
                DownloadManager.STATUS_PAUSED -> _state.value = State.Downloading(done, total, waitingForWifi = reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI)
                else -> _state.value = State.Downloading(done, total)
            }
            delay(1000)
        }
    }

    companion object {
        const val FILE_NAME = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm"
        const val URL = "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/main/$FILE_NAME"
        const val EXPECTED_BYTES = 977_000_000L
        private const val MIN_BYTES = 900_000_000L
    }
}
