package app.mymusic.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.mymusic.AppContainer
import app.mymusic.data.db.ListeningEventEntity
import app.mymusic.data.db.OfflineRuleEntity
import app.mymusic.data.db.OverrideEntity
import app.mymusic.data.settings.AppPrefs
import app.mymusic.data.sync.LibrarySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Backup of everything that is *yours* and can't be re-downloaded from the server: listening history,
 * artist corrections, offline rules and settings. Gzipped JSON with a format version.
 * The password is never included (the file may end up in a cloud folder) — after a restore only the
 * password has to be entered again. The music itself stays on the server; offline copies are re-fetched.
 */
class BackupManager(private val context: Context, private val container: AppContainer) {

    data class Summary(val events: Int, val overrides: Int, val rules: Int)
    data class RestoreResult(val addedEvents: Int, val addedOverrides: Int, val rules: Int, val serverPrefilled: Boolean, val podcasts: Int = 0)

    suspend fun export(out: OutputStream): Summary = withContext(Dispatchers.IO) {
        val db = container.db
        val events = db.user().allListeningEvents()
        val overrides = db.user().overrides()
        val rules = db.offline().allRules()
        val config = container.settings.current()
        val prefs = container.settings.currentPrefs()
        val wifiOnly = container.settings.wifiOnlyDownloads.first()
        val root = JSONObject()
            .put("format", FORMAT).put("version", VERSION).put("createdAtMs", System.currentTimeMillis())
            .put("app", runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "")
            .put("server", JSONObject().apply {
                config?.let {
                    put("url", it.baseUrl); put("username", it.username); put("insecureHttp", it.insecureHttp)
                    put("trustedFingerprint", it.trustedFingerprint ?: ""); put("legacyAuth", it.legacyPasswordAuth)
                }
            })
            .put("prefs", JSONObject()
                .put("themeMode", prefs.themeMode).put("dynamicColor", prefs.dynamicColor)
                .put("streamQualityWifi", prefs.streamQualityWifi).put("streamQualityMobile", prefs.streamQualityMobile)
                .put("downloadQuality", prefs.downloadQuality).put("autoSyncHours", prefs.autoSyncHours)
                .put("scrobble", prefs.scrobble).put("useHistory", prefs.useHistory).put("lyricsLarge", prefs.lyricsLarge)
                .put("showReasons", prefs.showReasons).put("onlineLyrics", prefs.onlineLyrics).put("lyricsServer", prefs.lyricsServer).put("aiEnabled", prefs.aiEnabled).put("aiKind", prefs.aiKind).put("aiBaseUrl", prefs.aiBaseUrl).put("aiModel", prefs.aiModel).put("wifiOnlyDownloads", wifiOnly))
            .put("listeningEvents", JSONArray().apply {
                events.forEach { e -> put(JSONArray().put(e.trackId).put(e.startedAtMs).put(e.listenedMs).put(e.durationMs).put(if (e.skippedByUser) 1 else 0)) }
            })
            .put("overrides", JSONArray(overrides.map { it.payload }))
            .put("feedback", JSONArray().apply {
                db.feedback().all().forEach { f -> put(JSONArray().put(f.trackId).put(f.value).put(f.context ?: "").put(f.atMs)) }
            })
            .put("podcasts", JSONArray().apply {
                db.podcasts().allPodcasts().forEach { p -> put(JSONObject().put("feedUrl", p.feedUrl).put("autoDownload", p.autoDownload)) }
            })
            .put("episodeProgress", JSONArray().apply {
                db.podcasts().progressed().forEach { e -> put(JSONArray().put(e.id).put(if (e.played) 1 else 0).put(e.positionMs)) }
            })
            .put("offlineRules", JSONArray().apply {
                rules.forEach { r -> put(JSONObject().put("key", r.key).put("kind", r.kind).put("refId", r.refId ?: "").put("label", r.label).put("createdAtMs", r.createdAtMs)) }
            })
        GZIPOutputStream(out).bufferedWriter(Charsets.UTF_8).use { it.write(root.toString()) }
        Summary(events.size, overrides.size, rules.size)
    }

    /** Merges a backup into the app: nothing existing is deleted, duplicates are skipped. */
    suspend fun restore(input: InputStream): RestoreResult = withContext(Dispatchers.IO) {
        val text = GZIPInputStream(input).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(text)
        require(root.optString("format") == FORMAT) { "Das ist keine MyMusic-Sicherung." }
        require(root.optInt("version") <= VERSION) { "Diese Sicherung stammt aus einer neueren App-Version." }
        val db = container.db

        // Listening history (dedupe on track + start time)
        val existing = db.user().allListeningEvents().map { "${it.trackId}|${it.startedAtMs}" }.toHashSet()
        val events = root.optJSONArray("listeningEvents") ?: JSONArray()
        val newEvents = (0 until events.length()).mapNotNull { i ->
            val e = events.optJSONArray(i) ?: return@mapNotNull null
            val key = "${e.optString(0)}|${e.optLong(1)}"
            if (key in existing) null else ListeningEventEntity(trackId = e.optString(0), startedAtMs = e.optLong(1), listenedMs = e.optLong(2), durationMs = e.optLong(3), skippedByUser = e.optInt(4) == 1)
        }
        newEvents.chunked(1000).forEach { db.user().insertListeningEvents(it) }

        // Artist corrections
        val knownOverrides = db.user().overrides().map { it.payload }.toHashSet()
        val overrides = root.optJSONArray("overrides") ?: JSONArray()
        var addedOverrides = 0
        for (i in 0 until overrides.length()) {
            val payload = overrides.optString(i)
            if (payload.isNotEmpty() && payload !in knownOverrides) { db.user().insertOverride(OverrideEntity(payload = payload, createdAtMs = System.currentTimeMillis())); addedOverrides++ }
        }

        // Offline rules
        val rules = root.optJSONArray("offlineRules") ?: JSONArray()
        for (i in 0 until rules.length()) {
            val r = rules.getJSONObject(i)
            db.offline().upsert(OfflineRuleEntity(r.getString("key"), r.getString("kind"), r.optString("refId").ifEmpty { null }, r.optString("label"), r.optLong("createdAtMs")))
        }

        // Settings
        root.optJSONObject("prefs")?.let { p ->
            container.settings.updatePrefs { cur ->
                cur.copy(
                    themeMode = p.optString("themeMode", cur.themeMode), dynamicColor = p.optBoolean("dynamicColor", cur.dynamicColor),
                    streamQualityWifi = p.optString("streamQualityWifi", cur.streamQualityWifi), streamQualityMobile = p.optString("streamQualityMobile", cur.streamQualityMobile),
                    downloadQuality = p.optString("downloadQuality", cur.downloadQuality), autoSyncHours = p.optInt("autoSyncHours", cur.autoSyncHours),
                    scrobble = p.optBoolean("scrobble", cur.scrobble), useHistory = p.optBoolean("useHistory", cur.useHistory),
                    lyricsLarge = p.optBoolean("lyricsLarge", cur.lyricsLarge), showReasons = p.optBoolean("showReasons", cur.showReasons),
                    onlineLyrics = p.optBoolean("onlineLyrics", cur.onlineLyrics),
                    lyricsServer = p.optString("lyricsServer", cur.lyricsServer).ifBlank { cur.lyricsServer },
                    aiEnabled = p.optBoolean("aiEnabled", cur.aiEnabled), aiKind = p.optString("aiKind", cur.aiKind),
                    aiBaseUrl = p.optString("aiBaseUrl", cur.aiBaseUrl), aiModel = p.optString("aiModel", cur.aiModel),
                )
            }
            if (p.has("wifiOnlyDownloads")) container.settings.setWifiOnlyDownloads(p.optBoolean("wifiOnlyDownloads"))
        }

        // Server: offered on the setup screen if this device has none yet (password must be re-entered).
        var prefilled = false
        val server = root.optJSONObject("server")
        if (container.settings.current() == null && server != null && server.optString("url").isNotEmpty()) {
            container.settings.updatePrefs { it.copy(pendingServerUrl = server.optString("url"), pendingServerUser = server.optString("username")) }
            prefilled = true
        }

        // Ratings ("passt" / "passt nicht"): skip ones that are already there.
        root.optJSONArray("feedback")?.let { arr ->
            val known = db.feedback().all().map { "${it.trackId}|${it.context}|${it.atMs}" }.toHashSet()
            for (i in 0 until arr.length()) {
                val f = arr.getJSONArray(i)
                val ctx = f.optString(2).ifEmpty { null }
                if ("${f.getString(0)}|$ctx|${f.getLong(3)}" !in known)
                    db.feedback().insert(app.mymusic.data.db.TrackFeedbackEntity(trackId = f.getString(0), value = f.getInt(1), context = ctx, atMs = f.getLong(3)))
            }
        }

        // Podcasts: subscribe again (needs internet), then restore what you had heard.
        var podcastsRestored = 0
        root.optJSONArray("podcasts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                runCatching { container.podcasts.subscribe(p.getString("feedUrl")) }.onSuccess { id ->
                    podcastsRestored++
                    if (p.optBoolean("autoDownload")) db.podcasts().setAutoDownload(id, true)
                }
            }
        }
        root.optJSONArray("episodeProgress")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.getJSONArray(i)
                if (e.optInt(1) == 1) db.podcasts().setPlayed(e.getString(0), true) else db.podcasts().setProgress(e.getString(0), e.optLong(2))
            }
        }

        // Bring derived data up to date.
        if (addedOverrides > 0 && container.settings.lastSync.first() != null) runCatching { LibrarySync(db, null).resolveArtists() }
        container.brain.catalogChanged()
        runCatching { container.offline.reconcile() }
        RestoreResult(newEvents.size, addedOverrides, rules.length(), prefilled, podcastsRestored)
    }

    /** Writes a dated backup into the chosen folder and keeps the newest [keep] backups there. */
    suspend fun exportToFolder(treeUri: Uri, keep: Int = 7): Summary = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val name = "MyMusic-Sicherung-" + SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.GERMANY).format(Date()) + ".mymusic"
        val doc = DocumentsContract.createDocument(resolver, parent, "application/gzip", name) ?: error("Datei konnte nicht angelegt werden")
        val summary = resolver.openOutputStream(doc)?.use { export(it) } ?: error("Datei konnte nicht geschrieben werden")
        prune(treeUri, keep)
        summary
    }

    private fun prune(treeUri: Uri, keep: Int) {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val found = ArrayList<Pair<String, String>>() // (documentId, name)
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.startsWith("MyMusic-Sicherung-") && name.endsWith(".mymusic")) found += c.getString(0) to name
            }
        }
        found.sortedByDescending { it.second }.drop(keep).forEach { (docId, _) ->
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)) }
        }
    }

    companion object {
        const val FORMAT = "mymusic-backup"
        const val VERSION = 1
        fun suggestedName(): String = "MyMusic-Sicherung-" + SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY).format(Date()) + ".mymusic"
    }
}
