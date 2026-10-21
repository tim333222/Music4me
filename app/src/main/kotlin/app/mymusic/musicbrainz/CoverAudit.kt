package app.mymusic.musicbrainz

import app.mymusic.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.security.MessageDigest

/**
 * Finds albums that have no real cover on the server. Navidrome answers those with its placeholder image —
 * the very same picture for every such album. So: fetch tiny thumbnails, and any image that is shared by
 * several different albums is the placeholder. Works with any server, no guessing about how it looks.
 */
object CoverAudit {
    suspend fun findPlaceholders(container: AppContainer, albums: List<Pair<String, String?>>): Set<String> = withContext(Dispatchers.IO) {
        val config = container.config()
        if (config == null && container.hub == null) return@withContext emptySet()
        val http = config?.let(container::http) ?: app.mymusic.subsonic.SubsonicClient.defaultHttp
        val byHash = HashMap<String, MutableList<String>>()
        val noCover = HashSet<String>()
        for ((albumId, coverArt) in albums) {
            if (coverArt == null) { noCover += albumId; continue }
            val url = container.resolve(AppContainer.coverUri(coverArt, 48)) ?: continue
            val hash = runCatching {
                http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) null
                    else MessageDigest.getInstance("SHA-1").digest(r.body.bytes()).joinToString("") { "%02x".format(it) }
                }
            }.getOrNull() ?: continue
            byHash.getOrPut(hash) { mutableListOf() } += albumId
        }
        // The same picture for 4 or more different albums can only be the placeholder.
        noCover + byHash.values.filter { it.size >= 4 }.flatten()
    }
}
