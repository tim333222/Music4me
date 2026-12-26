package app.mymusic.musicbrainz

import app.mymusic.data.db.allFull
import app.mymusic.data.db.withProposals
import app.mymusic.AppContainer
import app.mymusic.core.meta.AlbumFix
import app.mymusic.core.meta.AlbumIdentifier
import app.mymusic.core.meta.DeezerCatalog
import app.mymusic.core.meta.HttpGet
import app.mymusic.core.meta.HttpReply
import app.mymusic.core.meta.ItunesCatalog
import app.mymusic.core.meta.MusicBrainzCatalog
import app.mymusic.core.meta.MusicCatalog
import app.mymusic.core.meta.LocalTrack
import app.mymusic.core.meta.ReleaseTrack
import app.mymusic.core.meta.TrackFix
import app.mymusic.data.db.AlbumCheckEntity
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.TrackMetaEntity
import app.mymusic.data.db.composer
import app.mymusic.data.db.composerJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A found release with its song-by-song comparison and the correction. */
typealias Checked = AlbumIdentifier.Checked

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

    /** Your songs as the shared engine (core module) compares them. */
    private fun local(tracks: List<TrackEntity>) = tracks.map { LocalTrack(it.id, it.title, it.artistCredit, it.durationSec, it.trackNumber, it.discNumber, it.composer) }

    /**
     * Finds the release that IS this album ([AlbumIdentifier]): album search in Deezer and Apple with a cleaned
     * title, then — for wrong or empty album names — the songs themselves vote for their album, MusicBrainz last.
     * Runs on the phone; results reach the hub (and every device) with the next sync.
     */
    suspend fun identify(album: AlbumEntity, tracks: List<TrackEntity>, onlyRelease: String? = null, query: String? = null): AlbumIdentifier.Outcome =
        withContext(Dispatchers.IO) {
            AlbumIdentifier.identify(album.name, album.artistCredit, album.year, local(tracks.filter { !it.missing }), testCatalogs ?: catalogs,
                keepArtists = container.world.isClassical(album.id) || isClassical(tracks), query = query, onlyRelease = onlyRelease)
        }

    /** The best cover for a found album: the catalogue's own, else the Cover Art Archive (this edition or any). */
    fun coverFor(c: Checked): String? = c.details.coverUrl
        ?: if (musicBrainz.owns(c.details.id)) runCatching { musicBrainz.frontCover(c.details.id, c.details.groupId) }.getOrNull() else null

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
        val sure = c?.sure == true
        val row = AlbumCheckEntity(
            albumId = album.id, mbReleaseId = c?.details?.id, mbTitle = c?.details?.title, mbArtist = c?.fix?.albumArtist,
            mbYear = c?.details?.year, mbTrackCount = c?.details?.tracks?.size, coverUrl = cover ?: old?.coverUrl,
            score = c?.let { it.combined + if (sure) 1.0 else 0.0 } ?: 0.0, checkedAtMs = System.currentTimeMillis(),
            useMbCover = old?.useMbCover ?: (cover != null && album.id in container.missingCovers.value),
            // A re-check of an already corrected album (classical: composer and performers) keeps the way back to your original files.
            proposalJson = c?.let { encode(Proposal(it.fix, applied = false, ignored = false, undo = decode(old?.proposalJson)?.takeIf { p -> p.applied }?.undo)) }
                ?.takeIf { it.length <= app.mymusic.data.db.MAX_JSON },
        )
        container.db.checks().upsert(row)
        container.hubSync.recordAlbumCheck(row)
        return row
    }

    // ------------------------------------------------------------------ applying

    /** Applies a correction to the library (all devices). Returns the number of changed songs. */
    suspend fun apply(albumId: String, rebuild: Boolean = true): Int = withContext(Dispatchers.IO) {
        val check = container.db.checks().get(albumId) ?: return@withContext 0
        val p = decode(check.proposalJson) ?: return@withContext 0
        if (p.applied) return@withContext 0
        val n = applyFix(albumId, check, p)
        if (rebuild) afterChange()
        n
    }

    /** After many corrections with rebuild = false: albums and artists rebuilt once (instead of after every album). */
    suspend fun finishBatch() = withContext(Dispatchers.IO) { afterChange() }

    /** "Alle sicheren übernehmen": every complete, sure correction at once. */
    suspend fun applyAllSure(): Int = withContext(Dispatchers.IO) {
        var n = 0
        for (c in container.db.checks().allFull()) {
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
        // What to restore on undo: the songs exactly as they are now (or, on a second correction, as they were before the first).
        val undo = p.undo ?: JSONArray()
        if (p.undo == null) songs.values.forEach { t ->
            undo.put(JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artistCredit ?: JSONObject.NULL).put("no", t.trackNumber ?: JSONObject.NULL)
                .put("disc", t.discNumber ?: JSONObject.NULL).put("album", t.albumTitle ?: JSONObject.NULL).put("aa", t.albumArtistCredit ?: JSONObject.NULL).put("year", t.year ?: JSONObject.NULL)
                .put("contrib", t.contributorsJson ?: JSONObject.NULL))
        }
        val genres = fix.genres.takeIf { it.isNotEmpty() }?.let { JSONArray(it.map { g -> g.replaceFirstChar(Char::uppercaseChar) }).toString() }
        var changed = 0
        for (tf in fix.tracks) {
            val t = songs[tf.trackId] ?: continue
            val old = container.db.trackMeta().get(t.id)
            val m = TrackMetaEntity(t.id, tf.title ?: old?.title, tf.artist ?: old?.artist, fix.album, fix.year ?: old?.year,
                tf.recordingId, fix.groupId, old?.origTitle ?: t.title, old?.origArtist ?: t.artistCredit, fix.confidence, now,
                trackNo = tf.trackNo ?: t.trackNumber, discNo = tf.disc ?: t.discNumber, albumArtist = fix.albumArtist, genre = genres,
                composer = tf.composer ?: old?.composer)
            container.db.trackMeta().upsert(m)
            lib.applyMeta(t.id, m.title, m.artist, m.album, m.year)
            lib.applyMetaExtra(t.id, m.trackNo, m.discNo, m.albumArtist, genres, m.composer?.let(::composerJson))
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
    /** Back to your files. [ignore]: and don't suggest it again (your choice); false: a wrong automatic correction — check afresh. */
    suspend fun undo(albumId: String, ignore: Boolean = true, rebuild: Boolean = true) = withContext(Dispatchers.IO) {
        val check = container.db.checks().get(albumId) ?: return@withContext
        val p = decode(check.proposalJson) ?: return@withContext
        val undo = p.undo ?: return@withContext
        val ids = ArrayList<String>()
        for (i in 0 until undo.length()) {
            val o = undo.getJSONObject(i)
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k)
            fun int(k: String) = if (o.isNull(k)) null else o.optInt(k)
            val id = o.getString("id"); ids += id
            lib.restoreMeta(id, o.getString("title"), str("artist"), int("no"), int("disc"), str("album"), str("aa"), int("year"),
                restoreContributors = o.has("contrib"), contributors = str("contrib"))
            container.hubSync.record("meta", container.hubIdOf(id), null)
        }
        container.db.trackMeta().delete(ids)
        val back = if (ignore) check.copy(proposalJson = encode(p.copy(applied = false, ignored = true, undo = null)))
            else check.copy(proposalJson = null, mbReleaseId = null, mbTitle = null, mbArtist = null, mbYear = null, mbTrackCount = null,
                coverUrl = null, score = 0.0, useMbCover = false, checkedAtMs = 0)
        container.db.checks().upsert(back)
        container.hubSync.recordAlbumCheck(back)
        if (rebuild) afterChange()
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
        /** HTTP for the shared catalogues (through the app's OkHttp). */
        private val httpGet = HttpGet { url, headers ->
            val http = app.mymusic.subsonic.SubsonicClient.defaultHttp.newBuilder()
                .connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS).readTimeout(25, java.util.concurrent.TimeUnit.SECONDS).build()
            val req = okhttp3.Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            http.newCall(req).execute().use { r -> HttpReply(r.code, r.body.string()) }
        }
        /** Artists seen at MusicBrainz (the check learns where they come from, for the DJ's language guesses). */
        val seenArtists = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, String>>()
        /** One instance of each catalogue for the whole app: their request limits hold across parallel albums. */
        val musicBrainz by lazy { MusicBrainzCatalog(httpGet, onArtists = { seenArtists.addAll(it) }) }
        val catalogs: List<MusicCatalog> by lazy { listOf(DeezerCatalog(httpGet), ItunesCatalog(httpGet), musicBrainz) }
        /** Tests only: catalogues answering from fixed data instead of the internet. */
        @Volatile var testCatalogs: List<MusicCatalog>? = null

        /** A pasted link → the release it names ("dz:…", "it:…" or a MusicBrainz ID), or null. */
        fun releaseFromLink(text: String): String? {
            val t = text.trim()
            Regex("deezer\\.(?:com|page\\.link)/(?:[a-z]{2}/)?album/(\\d+)").find(t)?.let { return "dz:" + it.groupValues[1] }
            Regex("(?:music|itunes)\\.apple\\.com/.*?(?:/|id)(\\d{5,})(?:\\?|$)").find(t)?.let { return "it:" + it.groupValues[1] }
            Regex("musicbrainz\\.org/release/([0-9a-f-]{36})").find(t)?.let { return it.groupValues[1] }
            return null
        }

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
                            .put("ot", t.oldTitle).put("oa", t.oldArtist ?: "").put("on", t.oldTrackNo ?: 0).put("od", t.oldDisc ?: 0)
                            .put("c", t.composer ?: "").put("oc", t.oldComposer ?: ""))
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
                    TrackFix(t.getString("id"), t.optString("rec"), t.s("t"), t.s("a"), t.i("n"), t.i("d"), t.optString("ot"), t.s("oa"), t.i("on"), t.i("od"),
                        composer = t.s("c"), oldComposer = t.s("oc"))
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
