package app.mymusic.discover

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import app.mymusic.core.meta.ReleaseMatcher
import app.mymusic.core.text.TextNormalizer
import app.mymusic.musicbrainz.FastSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A song with a 30-second preview. */
data class PreviewTrack(val title: String, val artist: String, val url: String?, val cover: String?)

/** An album you don't have yet (Deezer catalogue). */
data class Release(val id: Long, val title: String, val artist: String, val cover: String?, val date: String?, val type: String) {
    val year: Int? get() = date?.take(4)?.toIntOrNull()
    fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("artist", artist).put("cover", cover ?: "").put("date", date ?: "").put("type", type)
    companion object {
        fun of(o: JSONObject) = Release(o.getLong("id"), o.getString("title"), o.getString("artist"), o.optString("cover").ifBlank { null }, o.optString("date").ifBlank { null }, o.optString("type"))
    }
}

/** For one of your artists: what you have, what's missing. */
data class Gap(val artist: String, val have: Int, val total: Int, val missing: List<Release>)

data class Suggestion(val id: Long, val name: String, val picture: String?, val because: String)

data class DiscoverState(
    val updatedAt: Long = 0,
    val newReleases: List<Release> = emptyList(),
    val gaps: List<Gap> = emptyList(),
    val similar: List<Suggestion> = emptyList(),
    val wishlist: List<Release> = emptyList(),
    val running: Boolean = false,
    val progress: String? = null,
)

/**
 * Discovering and completing: compares your artists with Deezer's catalogue — what's new from them, which
 * of their albums you don't have yet, and which artists you might like but don't own. Plus your wishlist.
 * Results are kept on the phone and renewed once a week (or when you pull).
 */
class Discovery(private val context: Context, private val container: AppContainer) {
    private val file = File(context.filesDir, "discover.json")
    private val wishFile = File(context.filesDir, "wishlist.json")
    private val fast by lazy { FastSources(app.mymusic.subsonic.SubsonicClient.defaultHttp) }
    val state = MutableStateFlow(load())

    private fun load(): DiscoverState = runCatching {
        val o = JSONObject(file.readText())
        fun rel(a: JSONArray?) = a?.let { (0 until it.length()).map { i -> Release.of(it.getJSONObject(i)) } }.orEmpty()
        DiscoverState(
            o.optLong("at"), rel(o.optJSONArray("new")),
            o.optJSONArray("gaps")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { g -> Gap(g.getString("artist"), g.getInt("have"), g.getInt("total"), rel(g.optJSONArray("missing"))) } }.orEmpty(),
            o.optJSONArray("similar")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { x -> Suggestion(x.getLong("id"), x.getString("name"), x.optString("pic").ifBlank { null }, x.optString("because")) } }.orEmpty(),
            loadWishes(),
        )
    }.getOrDefault(DiscoverState(wishlist = loadWishes()))

    private fun loadWishes(): List<Release> = runCatching { JSONArray(wishFile.readText()).let { a -> (0 until a.length()).map { Release.of(a.getJSONObject(it)) } } }.getOrDefault(emptyList())

    fun isWished(id: Long) = state.value.wishlist.any { it.id == id }

    fun toggleWish(r: Release) {
        val list = state.value.wishlist.let { l -> if (l.any { it.id == r.id }) l.filter { it.id != r.id } else listOf(r) + l }
        wishFile.writeText(JSONArray(list.map { it.json() }).toString())
        state.value = state.value.copy(wishlist = list)
    }

    private fun key(title: String) = TextNormalizer.matchKey(ReleaseMatcher.cleanTitle(title)
        .replace(Regex("(?i)\\s*[(\\[][^)\\]]*(deluxe|edition|remaster|expanded|anniversary|version|bonus)[^)\\]]*[)\\]]"), ""))

    /** Renews everything (a few hundred quick requests to Deezer; about a minute for a big collection). */
    suspend fun refresh(onProgress: (String) -> Unit = {}): DiscoverState = withContext(Dispatchers.IO) {
        state.value = state.value.copy(running = true, progress = "Schaue nach deinen Künstlern …")
        try {
            val lib = container.db.library()
            val albums = lib.presentAlbums()
            val tracks = lib.presentTracks()
            val plays = tracks.groupBy { it.albumArtistCredit ?: it.artistCredit ?: "" }.mapValues { (_, ts) -> ts.sumOf { (it.playCount ?: 0) + 1 } }
            val owned = albums.groupBy { TextNormalizer.matchKey(it.artistCredit ?: "") }.mapValues { (_, list) -> list.map { key(it.name) }.toSet() }
            val ownedArtists = owned.keys
            val va = setOf("verschiedeneinterpreten", "variousartists", "various", "")
            // Your 30 most important artists (by listening and number of songs).
            val artists = plays.entries.filter { TextNormalizer.matchKey(it.key) !in va }.sortedByDescending { it.value }.take(30).map { it.key }
            val now = System.currentTimeMillis()
            val recentCutoff = java.time.LocalDate.now().minusDays(120).toString()
            val news = ArrayList<Release>(); val gaps = ArrayList<Gap>()
            val related = HashMap<Long, Pair<FastSources.DzArtist, MutableList<String>>>()
            for ((i, name) in artists.withIndex()) {
                val msg = "Prüfe $name (${i + 1}/${artists.size}) …"
                state.value = state.value.copy(progress = msg); onProgress(msg)
                val a = fast.deezerArtist(name) ?: continue
                val mine = owned[TextNormalizer.matchKey(name)].orEmpty()
                val all = fast.deezerArtistAlbums(a.id).map { it.copy(artist = a.name) }
                val studio = all.filter { it.type == "album" }.distinctBy { key(it.title) }
                val missing = studio.filter { key(it.title) !in mine && mine.none { m -> m.isNotEmpty() && (key(it.title).startsWith(m) || m.startsWith(key(it.title))) } }
                if (missing.isNotEmpty() && studio.size > missing.size) gaps += Gap(a.name, studio.size - missing.size, studio.size,
                    missing.map { Release(it.id, it.title, a.name, it.cover, it.date, it.type) })
                all.filter { (it.date ?: "") >= recentCutoff && key(it.title) !in mine }.distinctBy { key(it.title) }.take(3)
                    .forEach { news += Release(it.id, it.title, a.name, it.cover, it.date, it.type) }
                if (i < 12) fast.deezerRelated(a.id).filter { TextNormalizer.matchKey(it.name) !in ownedArtists }.take(8).forEach { r ->
                    related.getOrPut(r.id) { r to ArrayList() }.second += a.name
                }
            }
            val similar = related.values.sortedWith(compareByDescending<Pair<FastSources.DzArtist, MutableList<String>>> { it.second.size }.thenByDescending { it.first.fans })
                .take(20).map { (r, because) -> Suggestion(r.id, r.name, r.picture, "Weil du " + because.take(2).joinToString(" und ") + " hörst") }
            // Wishes you've since bought disappear by themselves.
            val wishes = loadWishes().filter { w -> key(w.title) !in owned[TextNormalizer.matchKey(w.artist)].orEmpty() }
            wishFile.writeText(JSONArray(wishes.map { it.json() }).toString())
            val result = DiscoverState(now, news.sortedByDescending { it.date }, gaps.sortedByDescending { it.have.toDouble() / it.total }, similar, wishes)
            save(result)
            state.value = result
            result
        } catch (e: Exception) {
            state.value = state.value.copy(running = false, progress = "Hat nicht geklappt: ${e.message ?: e.javaClass.simpleName}")
            state.value
        }
    }

    private fun save(s: DiscoverState) {
        file.writeText(JSONObject().put("at", s.updatedAt).put("new", JSONArray(s.newReleases.map { it.json() }))
            .put("gaps", JSONArray(s.gaps.map { g -> JSONObject().put("artist", g.artist).put("have", g.have).put("total", g.total).put("missing", JSONArray(g.missing.map { it.json() })) }))
            .put("similar", JSONArray(s.similar.map { JSONObject().put("id", it.id).put("name", it.name).put("pic", it.picture ?: "").put("because", it.because) })).toString())
    }

    suspend fun tracks(albumId: Long) = fast.deezerAlbumTracks(albumId)
    suspend fun topTracks(artistId: Long) = fast.deezerTopTracks(artistId)
}

/** Once a week: renews "Entdecken" and tells you when your artists have something new. */
class DiscoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MyMusicApp).container
        val before = c.discovery.state.value.newReleases.map { it.id }.toSet()
        val after = c.discovery.refresh()
        val fresh = after.newReleases.filter { it.id !in before }
        if (fresh.isNotEmpty() && before.isNotEmpty()) notify(fresh)
        return Result.success()
    }

    private fun notify(fresh: List<Release>) {
        val nm = applicationContext.getSystemService(android.app.NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL, "Neu von deinen Künstlern", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val intent = applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)?.putExtra("open", "discover")
        val pi = android.app.PendingIntent.getActivity(applicationContext, 7, intent, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val text = fresh.take(3).joinToString(" · ") { "${it.artist} – ${it.title}" }
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(if (fresh.size == 1) "Neu von ${fresh[0].artist}" else "${fresh.size} Neuerscheinungen deiner Künstler")
            .setContentText(text).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build()
        runCatching { nm.notify(4712, n) }
    }

    companion object {
        private const val CHANNEL = "new-releases"
        fun schedule(context: Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork("discover-weekly", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DiscoveryWorker>(7, TimeUnit.DAYS).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()).build())
    }
}
