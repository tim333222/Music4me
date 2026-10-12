package app.mymusic.core.search

import app.mymusic.core.artist.CreditRole
import app.mymusic.core.artist.Resolution
import app.mymusic.core.recommend.Catalog
import app.mymusic.core.text.TextNormalizer

enum class HitType { ARTIST, TRACK, ALBUM, PLAYLIST, GENRE }

data class SearchHit(val type: HitType, val id: String, val title: String, val score: Double, val why: String)

data class SearchResults(
    val artists: List<SearchHit>,
    val tracks: List<SearchHit>,
    val albums: List<SearchHit>,
    val playlists: List<SearchHit>,
    val genres: List<SearchHit>,
    /** Set when nothing matched well but a near spelling exists. */
    val didYouMean: String?,
) {
    val isEmpty get() = artists.isEmpty() && tracks.isEmpty() && albums.isEmpty() && playlists.isEmpty() && genres.isEmpty()
}

/**
 * Ranking/fuzzy layer. In the app, Room FTS4 narrows candidates for very large libraries and this
 * class ranks them; it can also run standalone over the in-memory key arrays (fast enough for tens of
 * thousands of entries per debounced keystroke).
 */
class SearchIndex(
    catalog: Catalog,
    private val resolution: Resolution,
    albumTitles: Map<String, String>,
    playlists: Map<String, String> = emptyMap(),
) {
    private class Entry(val type: HitType, val id: String, val title: String, val keys: List<String>, val words: List<String>)

    private val entries: List<Entry>
    private val trackIdsByArtist: Map<String, Set<String>>
    private val titleById = catalog.tracks.associate { it.id to it.title }

    init {
        val e = ArrayList<Entry>()
        resolution.artists.values.forEach { a ->
            e += Entry(HitType.ARTIST, a.id, a.displayName, a.names.map(TextNormalizer::matchKey).distinct(), words(a.names.joinToString(" ")))
        }
        catalog.tracks.forEach { t -> e += Entry(HitType.TRACK, t.id, t.title, listOf(TextNormalizer.matchKey(t.title), t.baseTitleKey), words(t.title)) }
        albumTitles.forEach { (id, title) -> e += Entry(HitType.ALBUM, id, title, listOf(TextNormalizer.matchKey(title)), words(title)) }
        playlists.forEach { (id, name) -> e += Entry(HitType.PLAYLIST, id, name, listOf(TextNormalizer.matchKey(name)), words(name)) }
        catalog.genreKeys.forEach { g -> e += Entry(HitType.GENRE, g, g, listOf(g), listOf(g)) }
        entries = e
        trackIdsByArtist = resolution.artists.keys.associateWith { resolution.tracksFor(it, setOf(CreditRole.PRIMARY, CreditRole.FEATURED, CreditRole.REMIXER)) }
    }

    private fun words(s: String) = TextNormalizer.clean(s).split(' ').map(TextNormalizer::matchKey).filter { it.isNotEmpty() }

    fun search(query: String, limitPerGroup: Int = 20): SearchResults {
        val q = TextNormalizer.matchKey(query)
        if (q.isEmpty()) return SearchResults(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null)
        val qWords = words(query)
        val tol = TextNormalizer.typoTolerance(q.length)
        val hits = ArrayList<SearchHit>()
        for (en in entries) {
            val s = scoreEntry(en, q, qWords, tol) ?: continue
            hits += SearchHit(en.type, en.id, en.title, s.first, s.second)
        }
        // Tracks credited to a matching artist — including featured appearances.
        val strongArtists = hits.filter { it.type == HitType.ARTIST && it.score >= 60 }
        val trackHits = hits.filter { it.type == HitType.TRACK }.associateBy { it.id }.toMutableMap()
        for (a in strongArtists) for (tid in trackIdsByArtist[a.id].orEmpty()) {
            val role = resolution.linksForTrack(tid).firstOrNull { it.artistId == a.id }?.role
            val why = if (role == CreditRole.FEATURED) "features ${a.title}" else if (role == CreditRole.REMIXER) "remixed by ${a.title}" else "by ${a.title}"
            val s = a.score * 0.7
            if ((trackHits[tid]?.score ?: 0.0) < s) trackHits[tid] = SearchHit(HitType.TRACK, tid, titleById[tid] ?: tid, s, why)
        }
        fun top(type: HitType) = hits.filter { it.type == type }.sortedByDescending { it.score }.take(limitPerGroup)
        val tracks = trackHits.values.sortedWith(compareByDescending<SearchHit> { it.score }.thenBy { it.title }).take(limitPerGroup * 5)
        val best = hits.maxOfOrNull { it.score } ?: 0.0
        val dym = if (best < 60) hits.filter { it.why.startsWith("similar") }.maxByOrNull { it.score }?.title else null
        return SearchResults(top(HitType.ARTIST), tracks, top(HitType.ALBUM), top(HitType.PLAYLIST), top(HitType.GENRE), dym)
    }

    private fun scoreEntry(e: Entry, q: String, qWords: List<String>, tol: Int): Pair<Double, String>? {
        var best: Pair<Double, String>? = null
        fun offer(s: Double, why: String) { if (best == null || s > best!!.first) best = s to why }
        for (k in e.keys) {
            when {
                k == q -> offer(100.0, if (k == e.keys.first()) "exact" else "alias")
                k.startsWith(q) -> offer(80.0 - (k.length - q.length) * 0.2, "starts with")
                q.length >= 3 && k.contains(q) -> offer(55.0, "contains")
            }
        }
        if (qWords.size > 1 && qWords.all { w -> e.words.any { it.startsWith(w) } }) offer(70.0, "all words")
        else if (qWords.size == 1 && e.words.any { it.startsWith(q) && it != e.keys.first() }) offer(65.0, "word starts with")
        if (best == null && tol > 0) {
            for (k in e.keys) {
                if (kotlin.math.abs(k.length - q.length) > tol) continue
                val d = TextNormalizer.editDistance(k, q, tol)
                if (d <= tol) offer(45.0 - d * 5, "similar spelling")
            }
        }
        return best
    }
}
