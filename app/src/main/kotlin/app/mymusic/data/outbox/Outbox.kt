package app.mymusic.data.outbox

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import app.mymusic.data.db.OfflineRuleEntity
import app.mymusic.data.db.PendingOpEntity
import app.mymusic.data.db.PlaylistEntity
import app.mymusic.data.db.PlaylistEntryEntity
import app.mymusic.data.sync.SyncWorker
import app.mymusic.download.OfflineManager
import app.mymusic.subsonic.SubsonicClient
import app.mymusic.subsonic.SubsonicException
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Offline-first server actions. Everything that changes the server (new playlist, favourite, scrobble) is
 * stored locally first and sent when the server is reachable — so saving never fails because the NAS is
 * offline, and nothing is lost.
 */
class Outbox(private val context: Context, private val container: AppContainer) {
    private val dao get() = container.db.outbox()
    val pendingCount = container.db.outbox().count()

    private suspend fun enqueue(type: String, payload: JSONObject) {
        dao.insert(PendingOpEntity(type = type, payload = payload.toString(), createdAtMs = System.currentTimeMillis()))
        OutboxWorker.kick(context)
    }

    suspend fun star(trackId: String, star: Boolean) = enqueue(if (star) "STAR" else "UNSTAR", JSONObject().put("id", trackId))

    suspend fun scrobble(trackId: String, timeMs: Long) = enqueue("SCROBBLE", JSONObject().put("id", trackId).put("time", timeMs))

    /** Saves a playlist on the device right away (playable, visible) and queues the upload. Returns its local ID. */
    suspend fun savePlaylist(name: String, trackIds: List<String>): String {
        if (container.hub != null) return savePlaylistOnHub("pl-" + UUID.randomUUID(), name, trackIds)
        return savePlaylistOnServer(name, trackIds)
    }

    /** NAS only: the playlist lives on the phone and goes to the hub with the next sync. */
    suspend fun savePlaylistOnHub(id: String, name: String, trackIds: List<String>): String {
        val tracks = container.brain.tracksInOrder(trackIds)
        val lib = container.db.library()
        lib.upsertPlaylists(listOf(PlaylistEntity(id = id, name = name, comment = null, songCount = tracks.size,
            durationSec = tracks.sumOf { it.durationSec ?: 0 }, changedAt = null, coverArt = tracks.firstOrNull()?.coverArt, syncGeneration = 0)))
        lib.replacePlaylistEntries(id, tracks.mapIndexed { i, t -> PlaylistEntryEntity(id, i, t.id) })
        container.hubSync.record("playlist", id, JSONObject().put("name", name).put("tracks", JSONArray(tracks.map { it.id })).toString())
        return id
    }

    private suspend fun savePlaylistOnServer(name: String, trackIds: List<String>): String {
        val localId = "local:" + UUID.randomUUID()
        val tracks = container.brain.tracksInOrder(trackIds)
        val lib = container.db.library()
        lib.upsertPlaylists(listOf(PlaylistEntity(
            id = localId, name = name, comment = null, songCount = tracks.size, durationSec = tracks.sumOf { it.durationSec ?: 0 },
            changedAt = null, coverArt = tracks.firstOrNull()?.coverArt, syncGeneration = 0,
        )))
        lib.replacePlaylistEntries(localId, tracks.mapIndexed { i, t -> PlaylistEntryEntity(localId, i, t.id) })
        enqueue("CREATE_PLAYLIST", JSONObject().put("localId", localId).put("name", name).put("songIds", JSONArray(tracks.map { it.id })))
        return localId
    }

    /** Sends everything that is waiting. Returns false if the server isn't reachable (try again later). */
    suspend fun process(): Boolean {
        val config = container.settings.current() ?: return true
        val client = container.client(config)
        var createdPlaylists = false
        for (op in dao.all()) {
            try {
                execute(op, client)
                if (op.type == "CREATE_PLAYLIST") createdPlaylists = true
                dao.delete(op.id)
            } catch (e: SubsonicException) {
                if (e.code == null) return false // unreachable: keep everything, retry later
                dao.failed(op.id, e.message)
                if (op.attempts + 1 >= 5) dao.delete(op.id) // the server keeps refusing this one
            } catch (e: Exception) {
                return false
            }
        }
        if (createdPlaylists) SyncWorker.start(context)
        return true
    }

    private suspend fun execute(op: PendingOpEntity, client: SubsonicClient) {
        val p = JSONObject(op.payload)
        when (op.type) {
            "STAR" -> client.call("star", listOf("id" to p.getString("id")))
            "UNSTAR" -> client.call("unstar", listOf("id" to p.getString("id")))
            "SCROBBLE" -> client.call("scrobble", listOf("id" to p.getString("id"), "submission" to "true", "time" to p.getLong("time").toString()))
            "CREATE_PLAYLIST" -> {
                val localId = p.getString("localId")
                val name = p.getString("name")
                val songs = p.getJSONArray("songIds").let { a -> List(a.length()) { a.getString(it) } }
                val resp = client.call("createPlaylist", listOf("name" to name) + songs.map { "songId" to it })
                val serverId = resp.optJSONObject("playlist")?.optString("id")?.takeIf { it.isNotEmpty() }
                // The local placeholder is replaced by the real server playlist on the next sync.
                val lib = container.db.library()
                lib.clearPlaylistEntries(localId)
                lib.deletePlaylist(localId)
                val rules = container.db.offline()
                val oldKey = OfflineManager.key(OfflineManager.PLAYLIST, localId)
                rules.allRules().firstOrNull { it.key == oldKey }?.let { r ->
                    rules.delete(oldKey)
                    if (serverId != null) rules.upsert(OfflineRuleEntity(OfflineManager.key(OfflineManager.PLAYLIST, serverId), r.kind, serverId, r.label, r.createdAtMs))
                }
            }
        }
    }
}

class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        if ((applicationContext as MyMusicApp).container.outbox.process()) Result.success() else Result.retry()

    companion object {
        private const val NAME = "outbox"
        fun kick(context: Context) {
            val req = OneTimeWorkRequestBuilder<OutboxWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}
