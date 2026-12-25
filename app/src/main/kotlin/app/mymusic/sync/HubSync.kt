package app.mymusic.sync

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
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import app.mymusic.data.db.DeletedTrackEntity
import app.mymusic.data.db.SyncChangeEntity
import app.mymusic.data.db.TrackFile
import app.mymusic.data.db.TrackMetaEntity
import app.mymusic.data.settings.ServerSettings
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Home sync with the MyMusic Hub on the NAS. Every change on this phone (corrections, ratings, deleted songs …)
 * is noted and sent; changes from other devices (later: the Mac) are fetched and applied. The first time,
 * the phone also fills the hub with the music files it doesn't have yet.
 */
class HubSync(private val context: Context, private val container: AppContainer) {
    private val dao get() = container.db.sync()
    private val prefs = context.getSharedPreferences("hub_sync", Context.MODE_PRIVATE)
    private val http = SubsonicClient.defaultHttp.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(5, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES).build()
    private val json = "application/json".toMediaType()

    val status = MutableStateFlow(prefs.getString("status", null))
    val pending = container.db.sync().pendingCount()

    /** This phone's ID in the sync (stays the same). */
    val deviceId: String get() = prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }

    private fun setStatus(s: String) { status.value = s; prefs.edit().putString("status", s).apply() }

    // ---- MusicBrainz results travel through the hub too: the check runs on one device, all others get the result
    /** Fetch everything from the hub again at the next sync (restores songs as they are in your files after a wrong correction). */
    fun refetchAll() { prefs.edit().putLong("seq", 0).apply() }

    suspend fun recordAlbumCheck(c: app.mymusic.data.db.AlbumCheckEntity) = record("albumcheck", c.albumId, JSONObject()
        .put("mb", c.mbReleaseId ?: "").put("title", c.mbTitle ?: "").put("artist", c.mbArtist ?: "").put("year", c.mbYear ?: 0)
        .put("tracks", c.mbTrackCount ?: 0).put("cover", c.coverUrl ?: "").put("score", c.score).put("at", c.checkedAtMs).put("use", c.useMbCover)
        .put("p", c.proposalJson ?: "").toString())

    suspend fun recordArtistInfo(a: app.mymusic.data.db.ArtistInfoEntity) = record("artist", a.nameKey, JSONObject()
        .put("mbid", a.mbid ?: "").put("name", a.name).put("country", a.country ?: "").put("type", a.type ?: "").put("begin", a.beginYear ?: 0)
        .put("tags", a.tags ?: "").put("at", a.checkedAtMs).toString())

    suspend fun recordMeta(m: TrackMetaEntity) = record("meta", m.trackId, JSONObject(metaJson(m.title, m.artist, m.album, m.year, m.mbRecordingId))
        .put("no", m.trackNo ?: 0).put("disc", m.discNo ?: 0).put("aa", m.albumArtist ?: "").put("genre", m.genre ?: "").put("comp", m.composer ?: "").toString())

    /** Notes a change for the hub and starts a sync soon (in the home network). */
    suspend fun record(collection: String, id: String, data: String?) {
        dao.put(SyncChangeEntity(collection, id, data, System.currentTimeMillis()))
        HubSyncWorker.kick(context)
    }

    private fun req(h: ServerSettings.Hub, path: String) = Request.Builder().url(h.url + path).header("Authorization", "Bearer ${h.key}")

    suspend fun test(h: ServerSettings.Hub): String = withContext(Dispatchers.IO) {
        try {
            val health = http.newCall(Request.Builder().url(h.url + "/api/v1/health").build()).execute().use { r ->
                if (!r.isSuccessful) return@withContext "Unter dieser Adresse antwortet kein MyMusic Hub (HTTP ${r.code})"
                JSONObject(r.body.string())
            }
            val body = JSONObject().put("deviceId", deviceId).put("since", Long.MAX_VALUE).put("changes", JSONArray()).toString().toRequestBody(json)
            http.newCall(req(h, "/api/v1/sync").post(body).build()).execute().use { r ->
                if (r.code == 401) "Hub gefunden, aber der Kopplungsschlüssel stimmt nicht"
                else if (!r.isSuccessful) "Hub antwortet mit HTTP ${r.code}"
                else "Hub erreichbar ✓ (Version ${health.optString("version")})"
            }
        } catch (e: Exception) { "Hub nicht erreichbar: ${e.message ?: e.javaClass.simpleName} – bist du im Heimnetz?" }
    }

    /** One full sync: send what's pending, apply what's new on the hub. */
    suspend fun syncNow(): String = withContext(Dispatchers.IO) {
        val h = container.settings.hub.first() ?: return@withContext "Kein Hub eingerichtet"
        container.refreshAlbumIds()
        seedOnce()
        var since = prefs.getLong("seq", 0); var up = 0; var down = 0; var libraryChanged = false
        val tracksChanged = ArrayList<JSONObject>(); val tracksRemoved = HashSet<String>()
        while (true) {
            // Up to 500 changes or about 1.5 MB per request, each change read on its own.
            val keys = dao.pendingKeys(500)
            val batch = ArrayList<SyncChangeEntity>()
            var bytes = 0
            for (k in keys) {
                val d = dao.dataOf(k.collection, k.id, k.updatedAt)
                batch += k.copy(data = d)
                bytes += d?.length ?: 0
                if (bytes > 1_500_000) break
            }
            val body = JSONObject().put("deviceId", deviceId).put("since", since).put("changes", JSONArray().apply {
                batch.forEach { c -> val (id, d) = toHub(c.collection, c.id, c.data); put(JSONObject().put("c", c.collection).put("id", id).put("d", d ?: JSONObject.NULL).put("t", c.updatedAt)) }
            }).toString().toRequestBody(json)
            val resp = http.newCall(req(h, "/api/v1/sync").post(body).build()).execute().use { r ->
                if (r.code == 401) throw IOException("Kopplungsschlüssel stimmt nicht")
                if (!r.isSuccessful) throw IOException("Hub antwortet mit HTTP ${r.code}")
                JSONObject(r.body.string())
            }
            if (resp.getLong("seq") < since) {
                // The hub was set up anew: start over — send everything this phone knows, fetch everything.
                prefs.edit().putLong("seq", 0).putBoolean("seeded", false).putBoolean("seeded2", false).putBoolean("seeded3", false).apply()
                since = 0; seedOnce(); continue
            }
            batch.forEach { dao.sent(it.collection, it.id, it.updatedAt) }
            up += batch.size
            val changes = resp.getJSONArray("changes")
            for (i in 0 until changes.length()) {
                val c = changes.getJSONObject(i)
                if (c.optString("dev") == deviceId) continue
                if (c.getString("c") == "track") { // the hub's music library
                    if (c.isNull("d")) tracksRemoved += c.getString("id") else tracksChanged += JSONObject(c.getString("d"))
                    down++; continue
                }
                val (aid, ad) = fromHub(c.getString("c"), c.getString("id"), if (c.isNull("d")) null else c.getString("d"))
                if (apply(c.getString("c"), aid, ad)) libraryChanged = true
                down++
            }
            since = resp.getLong("seq"); prefs.edit().putLong("seq", since).apply()
            if (!resp.optBoolean("more") && keys.size < 500 && batch.size == keys.size) break
        }
        if (tracksChanged.isNotEmpty() || tracksRemoved.isNotEmpty()) HubLibrary(container).apply(tracksChanged, tracksRemoved)
        if (!prefs.getBoolean("albums-v2", false)) {
            // New album logic (folders, classical): rebuilt once right away, without waiting for news from the hub.
            HubLibrary(container).rebuildAlbums()
            runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
            container.brain.catalogChanged()
            prefs.edit().putBoolean("albums-v2", true).apply()
        }
        else if (libraryChanged) {
            // Corrections from another device (e.g. a checked album) become visible here: songs and albums are rebuilt.
            HubLibrary(container).rebuildAlbums()
            runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
            container.brain.catalogChanged()
        }
        app.mymusic.playback.CoverPrefetchWorker.start(context) // every cover onto the phone while at home
        app.mymusic.sources.InboxUploadWorker.kick(context) // songs added on the go go to the NAS now
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        "Synchronisiert ✓ ($time) · $up gesendet, $down empfangen".also(::setStatus)
    }

    /**
     * Every device names songs by the hub's ID; this phone kept older IDs for songs it knew before the hub.
     * These two functions translate song references on the way out and back in.
     */
    private fun translate(collection: String, id: String, data: String?, toHub: Boolean): Pair<String, String?> {
        val map: (String) -> String = if (toHub) container::hubIdOf else container::appIdOf
        return when (collection) {
        "meta", "star", "deleted" -> map(id) to data
        "feedback", "listening" -> {
            val o = data?.let { JSONObject(it) }
            o?.optString("trackId")?.takeIf { it.isNotEmpty() }?.let { o.put("trackId", map(it)) }
            (map(id.substringBefore('@')) + "@" + id.substringAfter('@', "")) to o?.toString()
        }
        "albumcheck", "world" -> (if (toHub) container.hubAlbumIdOf(id) else container.appAlbumIdOf(id)) to data
        "playlist" -> id to data?.let { JSONObject(it) }?.let { o ->
            o.optJSONArray("tracks")?.let { a -> o.put("tracks", JSONArray((0 until a.length()).map { map(a.getString(it)) })) }; o.toString()
        }
        else -> id to data
        }
    }
    private fun toHub(c: String, id: String, d: String?) = translate(c, id, d, toHub = true)
    private fun fromHub(c: String, id: String, d: String?) = translate(c, id, d, toHub = false)

    /** Applies a change from another device. Returns true if the library itself changed. */
    private suspend fun apply(collection: String, id: String, data: String?): Boolean = when (collection) {
        "meta" -> data?.let { JSONObject(it) }?.let { o ->
            val t = container.db.library().tracksByIds(listOf(id)).firstOrNull()
            container.db.trackMeta().upsert(TrackMetaEntity(id, o.optString("title").ifBlank { null }, o.optString("artist").ifBlank { null },
                o.optString("album").ifBlank { null }, o.optInt("year").takeIf { it > 0 },
                o.optString("mbid").ifBlank { if (o.optString("title").isBlank()) null else "manual" }, null, // no title = "checked, nothing found"
                t?.title ?: o.optString("title"), t?.artistCredit, 1.0, System.currentTimeMillis(),
                trackNo = o.optInt("no").takeIf { it > 0 }, discNo = o.optInt("disc").takeIf { it > 0 },
                albumArtist = o.optString("aa").ifBlank { null }, genre = o.optString("genre").ifBlank { null },
                composer = o.optString("comp").ifBlank { null }))
            o.optInt("no").takeIf { it > 0 }.let { no ->
                container.db.library().applyMetaExtra(id, no, o.optInt("disc").takeIf { it > 0 }, o.optString("aa").ifBlank { null }, o.optString("genre").ifBlank { null },
                    o.optString("comp").ifBlank { null }?.let { app.mymusic.data.db.composerJson(it) })
            }
            true
        } ?: run { container.db.trackMeta().delete(listOf(id)); true } // undone on another device
        "feedback" -> {
            data?.let { JSONObject(it) }?.let { o ->
                val f = container.db.feedback()
                if (f.existsAt(o.getString("trackId"), o.getLong("atMs")) == 0)
                    f.insert(app.mymusic.data.db.TrackFeedbackEntity(trackId = o.getString("trackId"), value = o.getInt("value"),
                        context = o.optString("context").ifBlank { null }, atMs = o.getLong("atMs")))
            }
            false
        }
        "listening" -> {
            data?.let { JSONObject(it) }?.let { o ->
                val u = container.db.user()
                if (u.listeningExists(o.getString("trackId"), o.getLong("startedAtMs")) == 0)
                    u.insertListeningEvent(app.mymusic.data.db.ListeningEventEntity(trackId = o.getString("trackId"), startedAtMs = o.getLong("startedAtMs"),
                        listenedMs = o.getLong("listenedMs"), durationMs = o.getLong("durationMs"), skippedByUser = o.optBoolean("skipped")))
            }
            false
        }
        "world" -> { container.world.applyRemote(id, data); false }
        "albumcheck" -> {
            data?.let { JSONObject(it) }?.let { o ->
                container.db.checks().upsert(app.mymusic.data.db.AlbumCheckEntity(id, o.optString("mb").ifBlank { null }, o.optString("title").ifBlank { null },
                    o.optString("artist").ifBlank { null }, o.optInt("year").takeIf { it > 0 }, o.optInt("tracks").takeIf { it > 0 },
                    o.optString("cover").ifBlank { null }, o.optDouble("score", 0.0), o.optLong("at"), o.optBoolean("use"), o.optString("p").ifBlank { null }))
            }
            false
        }
        "artist" -> {
            data?.let { JSONObject(it) }?.let { o ->
                container.db.artistInfo().upsert(app.mymusic.data.db.ArtistInfoEntity(id, o.optString("mbid").ifBlank { null }, o.optString("name"),
                    o.optString("country").ifBlank { null }, o.optString("type").ifBlank { null }, o.optInt("begin").takeIf { it > 0 },
                    o.optString("tags").ifBlank { null }, o.optLong("at")))
            }
            true // artist knowledge feeds the DJ: rebuild
        }
        "podcast" -> {
            if (data == null) runCatching { container.podcasts.unsubscribe(id) }
            else JSONObject(data).optString("feed").takeIf { it.isNotBlank() }?.let { f -> runCatching { container.podcasts.subscribe(f) } }
            false
        }
        "star" -> { container.db.library().setStarred(id, data != null); false }
        "playlist" -> {
            val lib = container.db.library()
            if (data == null) { lib.clearPlaylistEntries(id); lib.deletePlaylist(id) }
            else {
                val o = JSONObject(data); val ids = o.getJSONArray("tracks").let { a -> List(a.length()) { a.getString(it) } }
                val tracks = container.brain.tracksInOrder(ids)
                lib.upsertPlaylists(listOf(app.mymusic.data.db.PlaylistEntity(id = id, name = o.optString("name", "Playlist"), comment = null, songCount = tracks.size,
                    durationSec = tracks.sumOf { it.durationSec ?: 0 }, changedAt = null, coverArt = tracks.firstOrNull()?.coverArt, syncGeneration = 0)))
                lib.replacePlaylistEntries(id, tracks.mapIndexed { i, t -> app.mymusic.data.db.PlaylistEntryEntity(id, i, t.id) })
            }
            false
        }
        "deleted" -> {
            dao.markDeleted(DeletedTrackEntity(id, data?.let { JSONObject(it).optString("path") }, System.currentTimeMillis()))
            container.db.library().hideDeleted()
            true
        }
        else -> false // collections newer apps may send (playlists, podcasts …) are kept for later versions
    }

    /** First sync: everything this phone already knows goes to the hub once. */
    private suspend fun seedOnce() {
        if (!prefs.getBoolean("seeded3", false)) {
            // Earlier MusicBrainz results (albums, covers, artist knowledge) go to the hub once.
            container.db.checks().allFull().forEach { recordAlbumCheck(it) }
            container.db.artistInfo().allOnce().forEach { recordArtistInfo(it) }
            prefs.edit().putBoolean("seeded3", true).apply()
        }
        if (!prefs.getBoolean("ids-v2", false)) {
            prefs.edit().putBoolean("seeded", false).putBoolean("seeded2", false).putBoolean("seeded3", false).putBoolean("ids-v2", true).apply()
        }
        if (!prefs.getBoolean("seeded2", false)) {
            // NAS only: favourites and playlists (also the ones from the old server) move to the hub once.
            val lib = container.db.library()
            lib.presentTracks().filter { it.starred }.forEach { dao.put(SyncChangeEntity("star", it.id, "1", System.currentTimeMillis())) }
            lib.playlistsOnce().forEach { p ->
                val ids = lib.playlistTrackIds(p.id)
                dao.put(SyncChangeEntity("playlist", p.id, JSONObject().put("name", p.name).put("tracks", JSONArray(ids)).toString(), System.currentTimeMillis()))
            }
            prefs.edit().putBoolean("seeded2", true).apply()
        }
        if (prefs.getBoolean("seeded", false)) return
        container.db.trackMeta().matched().forEach { m -> dao.put(SyncChangeEntity("meta", m.trackId, metaJson(m.title, m.artist, m.album, m.year, m.mbRecordingId), m.checkedAtMs)) }
        container.db.feedback().all().forEach { f -> dao.put(SyncChangeEntity("feedback", "${f.trackId}@${f.atMs}", feedbackJson(f.trackId, f.value, f.context, f.atMs), f.atMs)) }
        container.db.user().allListeningEvents().forEach { e ->
            dao.put(SyncChangeEntity("listening", "${e.trackId}@${e.startedAtMs}", listeningJson(e.trackId, e.startedAtMs, e.listenedMs, e.durationMs, e.skippedByUser), e.startedAtMs))
        }
        prefs.edit().putBoolean("seeded", true).apply()
    }

    // ---------------------------------------------------------------- music files (first fill of the hub)

    /** Path of a song in the hub's music folder: the real file path if known, otherwise Artist/Album/NN Title.ext. */
    fun relativePath(t: TrackFile): String {
        t.path?.trim()?.trimStart('/')?.takeIf { it.isNotEmpty() && '.' in it.substringAfterLast('/') }?.let { return it }
        val clean = { s: String? -> (s ?: "Unbekannt").replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), " ").trim().trim('.').ifEmpty { "Unbekannt" }.take(120) }
        val nn = t.trackNumber?.let { "%02d ".format(it) } ?: ""
        return "${clean(t.artistCredit)}/${clean(t.albumTitle)}/$nn${clean(t.title)}.${t.suffix ?: "mp3"}"
    }

    /** Result of an upload stage: uploaded now, unavailable (neither on the phone nor on a server), not reached yet. */
    data class UploadResult(val uploaded: Int, val unavailable: Int, val remaining: Int, val total: Int)

    /**
     * Uploads every song the hub doesn't have yet — straight from this phone's offline downloads (read piece by piece,
     * no copy); only songs that aren't on the phone come from the old server, while it is still connected.
     * Resumes where it stopped. Songs available nowhere are counted, never retried forever.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun uploadMissing(budgetMs: Long, progress: suspend (Int, Int) -> Unit): UploadResult = withContext(Dispatchers.IO) {
        val h = container.settings.hub.first() ?: throw IOException("Kein Hub eingerichtet")
        val deleted = dao.deletedIds().toHashSet()
        val files = dao.files().filter { it.id !in deleted }
        val missing = ArrayList<TrackFile>()
        for (chunk in files.chunked(500)) {
            // size 0 = "is it there?" — offline copies may differ in size from the server's file
            val body = JSONObject().put("files", JSONArray().apply { chunk.forEach { put(JSONObject().put("path", relativePath(it)).put("size", 0)) } })
            val miss = http.newCall(req(h, "/api/v1/files/check").post(body.toString().toRequestBody(json)).build()).execute().use { r ->
                if (r.code == 401) throw IOException("Kopplungsschlüssel stimmt nicht")
                if (!r.isSuccessful) throw IOException("Hub antwortet mit HTTP ${r.code}")
                JSONObject(r.body.string()).getJSONArray("missing").let { a -> (0 until a.length()).map { a.getString(it) }.toHashSet() }
            }
            missing += chunk.filter { relativePath(it) in miss }
        }
        val cache = container.downloads.cache
        val config = container.config()
        val started = System.currentTimeMillis()
        var done = 0; var unavailable = 0; var reached = 0
        for (t in missing) {
            if (System.currentTimeMillis() - started > budgetMs) break
            reached++
            progress(done, missing.size)
            val path = URLEncoder.encode(relativePath(t), "UTF-8").replace("+", "%20")
            val key = AppContainer.trackUri(t.id).toString()
            val cachedLength = androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(key))
            val ok = if (cachedLength > 0 && cache.isCached(key, 0, cachedLength)) {
                // 1) from the phone: read the offline copy straight out of the download store
                val stream = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength() = cachedLength
                    override fun writeTo(sink: BufferedSink) {
                        val source = androidx.media3.datasource.cache.CacheDataSource(cache, null)
                        try {
                            source.open(androidx.media3.datasource.DataSpec.Builder().setUri(key).setKey(key).build())
                            val buf = ByteArray(64 * 1024)
                            while (true) { val n = source.read(buf, 0, buf.size); if (n < 0) break; sink.write(buf, 0, n) }
                        } finally { source.close() }
                    }
                }
                put(h, path, stream)
            } else if (config != null) {
                // 2) not on the phone: once more from the old server, while it is connected
                runCatching {
                    container.http(config).newCall(Request.Builder().url(container.requests(config).url("download", listOf("id" to t.id))).build()).execute().use { r ->
                        if (!r.isSuccessful) false else {
                            val length = r.body.contentLength()
                            put(h, path, object : RequestBody() {
                                override fun contentType() = "application/octet-stream".toMediaType()
                                override fun contentLength() = length
                                override fun writeTo(sink: BufferedSink) { sink.writeAll(r.body.source()) }
                            })
                        }
                    }
                }.getOrDefault(false)
            } else false
            if (ok) done++ else unavailable++
        }
        progress(done, missing.size)
        UploadResult(done, unavailable, missing.size - reached, missing.size).also {
            setStatus("Musik-Upload: ${it.uploaded} hochgeladen" + (if (it.unavailable > 0) ", ${it.unavailable} nicht verfügbar" else "") +
                (if (it.remaining > 0) ", ${it.remaining} folgen" else " – fertig ✓"))
        }
    }

    // ---------------------------------------------------------------- importing music from the phone

    /** Audio files in a chosen folder (e.g. Download), including sub-folders. */
    fun audioIn(tree: android.net.Uri): List<android.net.Uri> {
        val out = ArrayList<android.net.Uri>()
        fun walk(docId: String, depth: Int) {
            if (depth > 4) return
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            context.contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val mime = c.getString(1).orEmpty(); val name = c.getString(2).orEmpty()
                    if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) walk(id, depth + 1)
                    else if (mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in AUDIO) out += android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                }
            }
        }
        walk(android.provider.DocumentsContract.getTreeDocumentId(tree), 0)
        return out
    }

    /** Songs from the phone (e.g. purchases in Download): in the library at once, onto the NAS when it's reachable. */
    suspend fun importFiles(uris: List<android.net.Uri>): String = container.inbox.addUris(uris)

    /** Tidies the music folder on the NAS (hub 3+): write tags, move files. Returns per operation: null = ok, else the reason. */
    suspend fun organize(ops: org.json.JSONArray): List<String?> = withContext(Dispatchers.IO) {
        val h = container.hub ?: throw java.io.IOException("Kein Hub eingerichtet")
        val body = JSONObject().put("ops", ops).toString().toRequestBody(json)
        http.newCall(req(h, "/api/v1/organize").post(body).build()).execute().use { r ->
            if (r.code == 404) throw java.io.IOException("Dein Hub ist zu alt – bitte in der Docker-App das Image aktualisieren (Version 3).")
            if (!r.isSuccessful) throw java.io.IOException("Hub: HTTP ${r.code}")
            val res = JSONObject(r.body.string()).getJSONArray("results")
            (0 until res.length()).map { res.getJSONObject(it).let { o -> if (o.optBoolean("ok")) null else o.optString("error") } }
        }
    }

    /** Which of these paths already exist in the hub's music folder. */
    suspend fun existing(paths: List<String>): List<String> = withContext(Dispatchers.IO) {
        val h = container.settings.hub.first() ?: return@withContext emptyList()
        val body = JSONObject().put("files", JSONArray().apply { paths.forEach { put(JSONObject().put("path", it).put("size", 0)) } })
        val missing = http.newCall(req(h, "/api/v1/files/check").post(body.toString().toRequestBody(json)).build()).execute().use { r ->
            if (!r.isSuccessful) return@withContext emptyList()
            JSONObject(r.body.string()).getJSONArray("missing").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        }
        paths.filter { it !in missing }
    }

    /** Uploads one file to the hub's music folder. */
    suspend fun uploadFile(relativePath: String, file: java.io.File, overwrite: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val h = container.settings.hub.first() ?: return@withContext false
        put(h, URLEncoder.encode(relativePath, "UTF-8").replace("+", "%20") + if (overwrite) "&overwrite=true" else "", object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = file.length()
            override fun writeTo(sink: BufferedSink) { file.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; sink.write(b, 0, n) } } }
        })
    }

    private fun put(h: ServerSettings.Hub, encodedPath: String, body: RequestBody): Boolean =
        http.newCall(req(h, "/api/v1/files/content?path=$encodedPath").put(body).build()).execute().use { up ->
            if (up.code == 401) throw IOException("Kopplungsschlüssel stimmt nicht")
            up.isSuccessful
        }

    companion object {
        val AUDIO = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aiff", "alac", "wma")
        fun metaJson(title: String?, artist: String?, album: String?, year: Int?, mbid: String?) =
            JSONObject().put("title", title ?: "").put("artist", artist ?: "").put("album", album ?: "").put("year", year ?: 0).put("mbid", mbid ?: "").toString()
        fun listeningJson(trackId: String, startedAtMs: Long, listenedMs: Long, durationMs: Long, skipped: Boolean) =
            JSONObject().put("trackId", trackId).put("startedAtMs", startedAtMs).put("listenedMs", listenedMs).put("durationMs", durationMs).put("skipped", skipped).toString()
        fun feedbackJson(trackId: String, value: Int, context: String?, atMs: Long) =
            JSONObject().put("trackId", trackId).put("value", value).put("context", context ?: "").put("atMs", atMs).toString()
    }
}

/** Syncs data with the hub: soon after a change, and every hour while on Wi-Fi. */
class HubSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MyMusicApp).container
        if (c.settings.hub.first() == null) return Result.success()
        // The NAS may be off most of the day: a few quick retries, then simply the next hourly attempt (changes wait safely on the phone).
        return try { c.hubSync.syncNow(); Result.success() } catch (e: Exception) { if (runAttemptCount < 2) Result.retry() else Result.success() }
    }

    companion object {
        private val wifi get() = NetPolicy.constraints()
        fun kick(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork("hub-sync-now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<HubSyncWorker>().setConstraints(wifi).setInitialDelay(20, TimeUnit.SECONDS).build())
        /** A sync about a minute from now (after the hub has read newly uploaded files). */
        fun kickLater(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork("hub-sync-later", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<HubSyncWorker>().setConstraints(wifi).setInitialDelay(75, TimeUnit.SECONDS).build())
        fun schedule(context: Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork("hub-sync", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<HubSyncWorker>(1, TimeUnit.HOURS).setConstraints(wifi).build())
    }
}

/** First fill: uploads the music files in stages (Wi-Fi, or mobile data when allowed and not roaming), continuing by itself until the hub has everything. */
class HubUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sync = (applicationContext as MyMusicApp).container.hubSync
        return try {
            val r = sync.uploadMissing(8 * 60_000L) { d, t -> setProgress(workDataOf("done" to d, "total" to t)) }
            if (r.remaining > 0) start(applicationContext, append = true) // time ran out: next stage continues
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }

    companion object {
        const val NAME = "hub-upload"
        fun start(context: Context, append: Boolean = false) = WorkManager.getInstance(context).enqueueUniqueWork(NAME,
            if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<HubUploadWorker>().setConstraints(NetPolicy.constraints()).build())
    }
}
