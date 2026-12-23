package app.mymusic.musicbrainz

import app.mymusic.AppContainer
import app.mymusic.core.meta.AlbumFix
import app.mymusic.core.meta.AlbumFixer
import app.mymusic.core.meta.LocalTrack
import app.mymusic.core.meta.ReleaseMatcher
import app.mymusic.core.meta.ReleaseTrack
import app.mymusic.core.meta.TrackFix
import app.mymusic.core.meta.TracklistMatcher
import app.mymusic.data.db.AlbumCheckEntity
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.TrackMetaEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Makes a messy collection clean: every album is compared with MusicBrainz song by song (title, length,
 * position), and only a complete, checked correction is offered — album title, album artist, original year,
 * genres and each song's title, artist and number. Applying it changes the library on every device (through
 * the hub); your music files stay untouched, and every correction can be undone.
 */
class CollectionFixer(private val container: AppContainer) {
    private val lib get() = container.db.library()

    /** A checked album: the correction, plus whether it was applied, ignored, and what to restore on undo. */
    data class Proposal(val fix: AlbumFix, val applied: Boolean, val ignored: Boolean, val undo: JSONArray?)

    // ------------------------------------------------------------------ checking

    data class Checked(val details: app.mymusic.core.meta.ReleaseDetails, val result: TracklistMatcher.Result, val combined: Double, val fix: AlbumFix)

    private val fast by lazy { FastSources(app.mymusic.subsonic.SubsonicClient.defaultHttp) }

    /**
     * Finds the release that IS this album. Fast first: Deezer's catalogue (and Apple's, if Deezer doesn't know
     * it) are searched and their track lists compared with your songs — usually within a second. A sure match
     * is then looked up at MusicBrainz by its barcode (one request instead of seven). Only albums the fast
     * catalogues don't know go the slow, careful MusicBrainz way. [call] runs each MusicBrainz request
     * (it keeps MusicBrainz' one-per-second rule).
     */
    suspend fun identify(album: AlbumEntity, tracks: List<TrackEntity>, api: MusicBrainz, call: suspend (() -> Any?) -> Any?,
                         onlyRelease: String? = null, query: String? = null): Checked? = withContext(Dispatchers.IO) {
        val local = tracks.map { LocalTrack(it.id, it.title, it.artistCredit, it.durationSec, it.trackNumber, it.discNumber) }
        if (local.isEmpty()) return@withContext null
        val keepArtists = isClassical(tracks)
        fun check(details: app.mymusic.core.meta.ReleaseDetails, conf: Double): Checked {
            val r = TracklistMatcher.match(local, details)
            return Checked(details, r, conf * 0.3 + r.confidence * 0.7, AlbumFixer.propose(r, album.name, album.artistCredit, album.year, keepArtists))
        }
        fun good(c: Checked?) = c != null && c.result.sure && c.combined >= 0.85

        // 1) Fast catalogues.
        var best: Checked? = null
        if (onlyRelease == null) {
            val title = query ?: album.name
            val artist = if (query != null) null else album.artistCredit
            for (source in listOf("dz", "it")) {
                val found = try { if (source == "dz") fast.deezerSearch(artist, title) else fast.itunesSearch(artist, title) } catch (e: Exception) { emptyList() }
                val scored = found.mapNotNull { c ->
                    (ReleaseMatcher.score(album.name, album.artistCredit, local.size, album.year, c)?.confidence
                        ?: if (query != null) 0.5 else null)?.let { c to it }
                }.sortedByDescending { it.second }.take(3)
                for ((c, conf) in scored) {
                    val details = try { if (source == "dz") fast.deezerAlbum(c.id) else fast.itunesAlbum(c.id) } catch (e: Exception) { null } ?: continue
                    val checked = check(details, conf)
                    if (best == null || checked.combined > best!!.combined) best = checked
                    if (good(checked)) break
                }
                if (good(best)) break
            }
            // 2) Sure? Then MusicBrainz' own release through the barcode — exact, and with MusicBrainz IDs.
            val upc = best?.details?.barcode
            if (good(best) && upc != null) {
                @Suppress("UNCHECKED_CAST")
                val byCode = (try { call { api.searchReleases("barcode:$upc") } } catch (e: Exception) { null }) as? List<app.mymusic.core.meta.ReleaseCandidate>
                for (c in byCode.orEmpty().take(2)) {
                    val details = (try { call { api.releaseDetails(c.id) } } catch (e: Exception) { null }) as? app.mymusic.core.meta.ReleaseDetails ?: continue
                    val checked = check(details.copy(coverUrl = best!!.details.coverUrl), 0.95)
                    if (good(checked)) return@withContext checked
                }
                return@withContext best
            }
            if (good(best)) return@withContext best
        }

        // 3) The careful way: MusicBrainz search, up to three candidates opened.
        val candidates = LinkedHashMap<String, Double>()
        if (onlyRelease != null) candidates[onlyRelease] = 0.7
        else {
            val queries = if (query != null) listOf(query) else ReleaseMatcher.queries(album.name, album.artistCredit)
            for (q in queries) {
                @Suppress("UNCHECKED_CAST")
                val found = (try { call { api.searchReleases(q) } } catch (e: MusicBrainz.Rejected) { null }) as? List<app.mymusic.core.meta.ReleaseCandidate> ?: continue
                for (c in found) {
                    val m = ReleaseMatcher.score(album.name, album.artistCredit, local.size, album.year, c)
                        ?: if (query != null && c.score >= 70) ReleaseMatcher.Match(c, c.score / 200.0, ReleaseMatcher.Level.LIKELY) else null
                    if (m != null && m.confidence > (candidates[c.id] ?: -1.0)) candidates[c.id] = m.confidence
                }
                if (candidates.values.any { it >= 0.9 } && candidates.size >= 3) break
            }
        }
        for ((id, conf) in candidates.entries.sortedByDescending { it.value }.take(if (onlyRelease != null) 1 else 3)) {
            val details = (try { call { api.releaseDetails(id) } } catch (e: MusicBrainz.Rejected) { null }) as? app.mymusic.core.meta.ReleaseDetails ?: continue
            val checked = check(details, conf)
            if (best == null || checked.combined > best!!.combined) best = checked
            if (good(checked)) break
        }
        best?.takeIf { it.combined >= 0.55 && it.result.pairs.isNotEmpty() }
    }

    /** The best cover for a found album: Cover Art Archive for MusicBrainz releases, else the catalogue's own. */
    fun coverFor(c: Checked, api: MusicBrainz): String? =
        (if (MusicBrainz.isMusicBrainz(c.details.id)) runCatching { api.frontCover(c.details.id) ?: c.details.groupId?.let(api::groupCover) }.getOrNull() else null)
            ?: c.details.coverUrl

    private fun isClassical(tracks: List<TrackEntity>): Boolean {
        val classical = tracks.count { t ->
            val genres = t.genresJson?.let { g -> runCatching { JSONArray(g) }.getOrNull() }?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val composer = t.contributorsJson?.let { Regex("\"role\":\"composer\"[^}]*\"name\":\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            app.mymusic.core.recommend.MusicCharacter.isClassical(t.title, t.albumTitle, t.artistCredit, composer, genres)
        }
        return classical * 2 >= tracks.size
    }

    /** Saves a found correction for the album (and sends it to the hub, so no other device checks again). */
    suspend fun store(album: AlbumEntity, c: Checked?, cover: String?, old: AlbumCheckEntity?): AlbumCheckEntity {
        val sure = c != null && c.fix.sure && c.combined >= 0.8
        val row = AlbumCheckEntity(
            albumId = album.id, mbReleaseId = c?.details?.id, mbTitle = c?.details?.title, mbArtist = c?.fix?.albumArtist,
            mbYear = c?.details?.year, mbTrackCount = c?.details?.tracks?.size, coverUrl = cover ?: old?.coverUrl,
            score = c?.let { it.combined + if (sure) 1.0 else 0.0 } ?: 0.0, checkedAtMs = System.currentTimeMillis(),
            useMbCover = old?.useMbCover ?: (cover != null && album.id in container.missingCovers.value),
            proposalJson = c?.let { encode(Proposal(it.fix, applied = false, ignored = false, undo = null)) },
        )
        container.db.checks().upsert(row)
        container.hubSync.recordAlbumCheck(row)
        return row
    }

    // ------------------------------------------------------------------ applying

    /** Applies a correction to the library (all devices). Returns the number of changed songs. */
    suspend fun apply(albumId: String): Int = withContext(Dispatchers.IO) {
        val check = container.db.checks().get(albumId) ?: return@withContext 0
        val p = decode(check.proposalJson) ?: return@withContext 0
        if (p.applied) return@withContext 0
        val n = applyFix(albumId, check, p)
        afterChange()
        n
    }

    /** "Alle sicheren übernehmen": every complete, sure correction at once. */
    suspend fun applyAllSure(): Int = withContext(Dispatchers.IO) {
        var n = 0
        for (c in container.db.checks().allOnce()) {
            val p = decode(c.proposalJson) ?: continue
            if (p.applied || p.ignored || !p.fix.sure || c.score < 1.0 || p.fix.changeCount == 0) continue
            n += applyFix(c.albumId, c, p)
        }
        if (n > 0) afterChange()
        n
    }

    private suspend fun applyFix(albumId: String, check: AlbumCheckEntity, p: Proposal): Int {
        val fix = p.fix
        val now = System.currentTimeMillis()
        val songs = lib.tracksByIds(fix.tracks.map { it.trackId }).associateBy { it.id }
        // What to restore on undo: the songs exactly as they are now.
        val undo = JSONArray()
        songs.values.forEach { t ->
            undo.put(JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artistCredit ?: JSONObject.NULL).put("no", t.trackNumber ?: JSONObject.NULL)
                .put("disc", t.discNumber ?: JSONObject.NULL).put("album", t.albumTitle ?: JSONObject.NULL).put("aa", t.albumArtistCredit ?: JSONObject.NULL).put("year", t.year ?: JSONObject.NULL))
        }
        val genres = fix.genres.takeIf { it.isNotEmpty() }?.let { JSONArray(it.map { g -> g.replaceFirstChar(Char::uppercaseChar) }).toString() }
        var changed = 0
        for (tf in fix.tracks) {
            val t = songs[tf.trackId] ?: continue
            val old = container.db.trackMeta().get(t.id)
            val m = TrackMetaEntity(t.id, tf.title ?: old?.title, tf.artist ?: old?.artist, fix.album, fix.year ?: old?.year,
                tf.recordingId, fix.groupId, old?.origTitle ?: t.title, old?.origArtist ?: t.artistCredit, fix.confidence, now,
                trackNo = tf.trackNo ?: t.trackNumber, discNo = tf.disc ?: t.discNumber, albumArtist = fix.albumArtist, genre = genres)
            container.db.trackMeta().upsert(m)
            lib.applyMeta(t.id, m.title, m.artist, m.album, m.year)
            lib.applyMetaExtra(t.id, m.trackNo, m.discNo, m.albumArtist, genres)
            container.hubSync.recordMeta(m)
            if (tf.changes || fix.albumChanged || fix.yearChanged || fix.artistChanged) changed++
        }
        val done = check.copy(score = if (check.score >= 1.0) check.score else 1.0 + check.score,
            proposalJson = encode(p.copy(applied = true, undo = undo)))
        container.db.checks().upsert(done)
        container.hubSync.recordAlbumCheck(done)
        return changed
    }

    /** Puts an album back exactly as it was before the correction. */
    suspend fun undo(albumId: String) = withContext(Dispatchers.IO) {
        val check = container.db.checks().get(albumId) ?: return@withContext
        val p = decode(check.proposalJson) ?: return@withContext
        val undo = p.undo ?: return@withContext
        val ids = ArrayList<String>()
        for (i in 0 until undo.length()) {
            val o = undo.getJSONObject(i)
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k)
            fun int(k: String) = if (o.isNull(k)) null else o.optInt(k)
            val id = o.getString("id"); ids += id
            lib.restoreMeta(id, o.getString("title"), str("artist"), int("no"), int("disc"), str("album"), str("aa"), int("year"))
            container.hubSync.record("meta", container.hubIdOf(id), null)
        }
        container.db.trackMeta().delete(ids)
        val back = check.copy(proposalJson = encode(p.copy(applied = false, ignored = true, undo = null)))
        container.db.checks().upsert(back)
        container.hubSync.recordAlbumCheck(back)
        afterChange()
    }

    /** "Ignorieren": the album stays as it is and is not suggested again. */
    suspend fun ignore(albumId: String) {
        val check = container.db.checks().get(albumId) ?: return
        val p = decode(check.proposalJson) ?: return
        val row = check.copy(proposalJson = encode(p.copy(ignored = true)))
        container.db.checks().upsert(row)
        container.hubSync.recordAlbumCheck(row)
    }

    private suspend fun afterChange() {
        app.mymusic.sync.HubLibrary(container).rebuildAlbums()
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
    }

    companion object {
        fun encode(p: Proposal): String {
            val f = p.fix
            return JSONObject()
                .put("v", 1).put("rel", f.releaseId).put("rg", f.groupId ?: "").put("album", f.album).put("aa", f.albumArtist).put("year", f.year ?: 0)
                .put("genres", JSONArray(f.genres)).put("conf", f.confidence).put("sure", f.sure)
                .put("oAlbum", f.oldAlbum).put("oAa", f.oldAlbumArtist ?: "").put("oYear", f.oldYear ?: 0)
                .put("applied", p.applied).put("ignored", p.ignored).put("undo", p.undo ?: JSONArray())
                .put("tracks", JSONArray().apply {
                    f.tracks.forEach { t ->
                        put(JSONObject().put("id", t.trackId).put("rec", t.recordingId).put("t", t.title ?: "").put("a", t.artist ?: "").put("n", t.trackNo ?: 0).put("d", t.disc ?: 0)
                            .put("ot", t.oldTitle).put("oa", t.oldArtist ?: "").put("on", t.oldTrackNo ?: 0).put("od", t.oldDisc ?: 0))
                    }
                })
                .put("missing", JSONArray().apply { f.missing.forEach { m -> put(JSONObject().put("t", m.title).put("n", m.position).put("d", m.disc).put("l", m.lengthSec ?: 0)) } })
                .put("extra", JSONArray(f.extraIds))
                .toString()
        }

        fun decode(json: String?): Proposal? = json?.takeIf { it.isNotBlank() }?.let { s ->
            runCatching {
                val o = JSONObject(s)
                fun JSONObject.s(k: String) = optString(k).ifBlank { null }
                fun JSONObject.i(k: String) = optInt(k).takeIf { it > 0 }
                val tracks = o.optJSONArray("tracks")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty().map { t ->
                    TrackFix(t.getString("id"), t.optString("rec"), t.s("t"), t.s("a"), t.i("n"), t.i("d"), t.optString("ot"), t.s("oa"), t.i("on"), t.i("od"))
                }
                val missing = o.optJSONArray("missing")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty().map { m ->
                    ReleaseTrack("", m.optString("t"), "", m.i("l"), m.optInt("n"), m.optInt("d", 1))
                }
                val extra = o.optJSONArray("extra")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                val genres = o.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                Proposal(
                    AlbumFix(o.getString("rel"), o.s("rg"), o.getString("album"), o.getString("aa"), o.i("year"), genres, tracks, missing, extra,
                        o.optDouble("conf", 0.0), o.optBoolean("sure"), o.optString("oAlbum"), o.s("oAa"), o.i("oYear")),
                    o.optBoolean("applied"), o.optBoolean("ignored"), o.optJSONArray("undo")?.takeIf { it.length() > 0 },
                )
            }.getOrNull()
        }
    }
}
