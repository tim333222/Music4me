package app.mymusic.core.meta

import app.mymusic.core.text.TextNormalizer
import kotlin.math.ceil

/**
 * Finds the release that IS one of your albums — the heart of "Sammlung prüfen", shared by the app and the hub.
 *
 * Three ways in, cheapest first:
 *  1. **Album search** in the fast catalogues (Deezer, Apple) with a cleaned title ("Back In Black [Remastered] CD1"
 *     → "Back In Black") and the main artist.
 *  2. **Song vote**: every song of the album is looked up on its own; the album most of your songs are on wins.
 *     This finds albums whose name in your files is wrong, empty or "Unbekanntes Album", and best-ofs named "CD1".
 *  3. **MusicBrainz**, careful and slow, for what the fast catalogues don't know.
 * Every candidate is compared with your songs track by track ([TracklistMatcher]); only a complete, checked
 * match is "sure". A sure Deezer match is upgraded to its exact MusicBrainz release through the barcode.
 */
object AlbumIdentifier {
    data class Checked(val details: ReleaseDetails, val result: TracklistMatcher.Result, val combined: Double, val fix: AlbumFix, val via: String) {
        /** Safe to apply without asking. */
        val sure: Boolean get() = result.sure && combined >= 0.85
    }

    /** [best]: the found release or null. [incomplete]: a catalogue was down — ask again later instead of "not found". */
    data class Outcome(val best: Checked?, val incomplete: Boolean, val tried: List<String>)

    private val junkNames = setOf("unbekanntesalbum", "unknownalbum", "unknown", "unbekannt", "importiert", "singles", "single", "album",
        "musik", "music", "neu", "new", "download", "downloads", "diverse", "various", "sonstige", "misc", "")

    /** Album names that say nothing ("Unbekanntes Album", "Singles", "Downloads", "CD1"): only the songs can tell. */
    fun isJunkAlbum(name: String?): Boolean {
        if (name == null) return true
        val k = TextNormalizer.matchKey(ReleaseMatcher.cleanTitle(name))
        return k in junkNames || Regex("^(cd|disc|disk|track|titel)\\d*$").matches(k) || k.all { it.isDigit() }
    }

    fun identify(
        album: String,
        albumArtist: String?,
        year: Int?,
        local: List<LocalTrack>,
        catalogs: List<MusicCatalog>,
        keepArtists: Boolean = false,
        /** Your own search words (manual search): replace album and artist. */
        query: String? = null,
        /** Check exactly this release (pasted link or chosen in the list). */
        onlyRelease: String? = null,
        maxVotes: Int = 8,
    ): Outcome {
        if (local.isEmpty()) return Outcome(null, false, emptyList())
        var incomplete = false
        val down = HashSet<String>()
        val tried = ArrayList<String>()
        val opened = HashSet<String>()
        var best: Checked? = null

        fun <T> ask(cat: MusicCatalog, block: () -> T): T? {
            if (cat.key in down) return null
            return try { block() } catch (e: CatalogDown) { down += cat.key; incomplete = true; null } catch (e: Exception) { null }
        }
        fun checkFn(details: ReleaseDetails, conf: Double, via: String): Checked {
            val r = TracklistMatcher.match(local, details)
            val combined = conf * 0.3 + r.confidence * 0.7
            return Checked(details, r, combined, AlbumFixer.propose(r, album, albumArtist, year, keepArtists), via)
        }
        fun consider(cat: MusicCatalog, id: String, conf: Double, via: String): Checked? {
            if (!opened.add(id)) return null
            val details = ask(cat) { cat.album(id, keepArtists) } ?: return null
            // Never your album: pan-flute/karaoke/tribute versions, or an album by somebody else.
            if (query == null && onlyRelease == null && !acceptable(details, album, albumArtist, keepArtists)) return null
            return checkFn(details, conf, via)
        }
        fun keep(c: Checked?) { if (c != null && (best == null || c.combined > best!!.combined)) best = c }
        fun good() = best?.sure == true

        if (onlyRelease != null) {
            val cat = catalogs.firstOrNull { it.owns(onlyRelease) } ?: return Outcome(null, false, emptyList())
            tried += cat.key
            keep(consider(cat, onlyRelease, 0.7, "link"))
            return Outcome(best?.takeIf { it.result.pairs.isNotEmpty() }, incomplete, tried)
        }

        val title = query ?: album
        val artist = if (query != null) null else albumArtist
        val junk = query == null && isJunkAlbum(album)

        // 1) Album search in the fast catalogues.
        if (!junk) for (cat in catalogs.filter { it.fast }) {
            tried += cat.key
            val found = ask(cat) { cat.searchAlbums(artist, title) }.orEmpty()
            val scored = found.mapNotNull { c ->
                val conf = ReleaseMatcher.score(title, artist, local.size, year, c)?.confidence ?: if (query != null) 0.5 else null
                conf?.let { c to it }
            }.sortedByDescending { it.second }.take(3)
            for ((c, conf) in scored) keep(consider(cat, c.id, conf, "album")) // all three: the edition that fits best wins
            if (good()) break
        }

        // 2) Song vote: the album most of your songs are on.
        if (!good()) for (cat in catalogs.filter { it.fast }) {
            if (cat.key in down) continue
            val songs = pickSongs(local, if (cat.key == "it") minOf(4, maxVotes) else maxVotes)
            if (songs.isEmpty()) break
            tried += cat.key + "-songs"
            val votes = HashMap<String, Int>()
            for (s in songs) {
                val searchArtist = s.artist?.takeIf { !ReleaseMatcher.isPlaceholderArtist(it) } ?: albumArtist
                val hits = ask(cat) { cat.searchSongs(s.title, searchArtist) } ?: if (cat.key in down) break else continue
                hits.filter { h -> fits(s, searchArtist, h) && (!isImitation(h.albumTitle + " " + h.title + " " + h.artist) || isImitation(album)) }
                    .map { it.albumId }.distinct().forEach { votes[it] = (votes[it] ?: 0) + 1 }
            }
            val need = if (songs.size <= 2) 1 else maxOf(2, ceil(songs.size * 0.34).toInt())
            for ((id, n) in votes.entries.filter { it.value >= need }.sortedByDescending { it.value }.take(3)) {
                keep(consider(cat, id, 0.55 + 0.45 * n / songs.size, "songs")) // all of them: deluxe vs. standard edition
            }
            if (good()) break
        }

        // 3) Sure? Then the exact MusicBrainz release through the barcode (MusicBrainz IDs for the tags).
        // Classical: also when not yet sure — MusicBrainz knows composer, work and performers, and its titles often fit better.
        val upc = best?.details?.barcode
        if (upc != null && catalogs.firstOrNull { it.owns(best!!.details.id) }?.key != "mb" && (good() || (keepArtists && best!!.combined >= 0.6))) {
            for (mb in catalogs.filter { it.key == "mb" }) {
                tried += "mb-barcode"
                val cover = best!!.details.coverUrl
                for (d in ask(mb) { mb.byBarcode(upc, keepArtists) }.orEmpty()) {
                    val c = checkFn(d.copy(coverUrl = d.coverUrl ?: cover), 0.95, "barcode")
                    if (c.sure) return Outcome(c, incomplete, tried)
                    if (keepArtists && c.combined > best!!.combined) best = c
                }
            }
            if (good()) return Outcome(best, incomplete, tried)
        }
        if (good()) return Outcome(best, incomplete, tried)

        // 4) The careful way: MusicBrainz' own search.
        if (!junk) for (cat in catalogs.filter { !it.fast }) {
            tried += cat.key
            val found = ask(cat) { cat.searchAlbums(artist, title) }.orEmpty()
            val scored = found.mapNotNull { c ->
                val m = ReleaseMatcher.score(title, artist, local.size, year, c)?.confidence
                    ?: if (query != null && c.score >= 70) c.score / 200.0 else null
                m?.let { c to it }
            }.sortedByDescending { it.second }.take(3)
            for ((c, conf) in scored) { keep(consider(cat, c.id, conf, "album")); if (good()) break }
        }
        return Outcome(best?.takeIf { it.combined >= 0.55 && it.result.pairs.isNotEmpty() }, incomplete, tried)
    }

    private val imitationRx = Regex(
        "(?i)pan\\s?fl(u|ö|oe)te|panpipe|karaoke|tribute|\\bcovers?\\b|cover version|in the style of|made famous|originally performed|as performed by|" +
            "instrumental versions?|piano versions?|lullaby|lullabies|rockabye baby|music box|spieluhr|8[- ]?bit|vitamin string quartet|string quartet tribute|" +
            "\\bsped up\\b|\\bslowed\\b|nightcore|kinderlieder version|relaxing (piano|guitar)|for babies|für babys|\\bremake\\b|soundalike|sound-alike|" +
            "\\bplays\\b.*\\bhits\\b|\\bperforms\\b|\\bsings\\b.*\\bhits\\b|ultimate .* tribute|workout|fitness|gym mix|lounge versions?|bossa nova versions?|" +
            "reggae versions?|acoustic versions?|orchestral versions?|symphonic versions?|plays the music of|plays the songs of|celebrates|salute to|homage"
    )

    /** Covers and imitations ("Panflute plays Elton John", "Karaoke Hits", "Tribute to …"): never taken for the original. */
    fun isImitation(text: String?): Boolean = text != null && imitationRx.containsMatchIn(text)

    /**
     * Can this release be your album at all? Not an imitation (unless your album is one), and — outside classical,
     * where catalogues credit composers — by the same artist as your album (or a compilation when yours is one).
     */
    fun acceptable(d: ReleaseDetails, album: String, albumArtist: String?, classical: Boolean): Boolean {
        if (!isImitation(album) && (isImitation(d.title) || isImitation(d.artistCredit) ||
                d.tracks.count { isImitation(it.title) || isImitation(it.artistCredit) } * 2 > d.tracks.size)) return false
        if (classical) return true
        val mine = albumArtist?.takeIf { !ReleaseMatcher.isPlaceholderArtist(it) && !it.startsWith("Verschiedene") && !it.startsWith("Various") } ?: return true
        val theirs = d.artistCredit
        if (ReleaseMatcher.isPlaceholderArtist(theirs) || theirs.startsWith("Various") || theirs.startsWith("Verschiedene")) {
            // A compilation can't be one artist's album — unless most of its tracks are by that artist (a best-of).
            return d.tracks.count { t -> ReleaseMatcher.similarity(ReleaseMatcher.mainArtist(mine), ReleaseMatcher.mainArtist(t.artistCredit)) >= 0.6 } * 2 > d.tracks.size
        }
        return maxOf(ReleaseMatcher.similarity(mine, theirs), ReleaseMatcher.similarity(ReleaseMatcher.mainArtist(mine), ReleaseMatcher.mainArtist(theirs))) >= 0.5
    }

    /** Songs worth looking up: real titles, spread over the album (first, last and in between). */
    fun pickSongs(local: List<LocalTrack>, max: Int): List<LocalTrack> {
        val real = local.filter { !TracklistMatcher.isPlaceholderTitle(it.title) && TitleClean.strip(it.title).length >= 2 }
            .sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackNumber ?: 999 }))
        if (real.size <= max) return real
        val step = real.size.toDouble() / max
        return (0 until max).map { real[(it * step).toInt()] }.distinct()
    }

    /** A search hit counts as "this song" when title and artist agree and the length fits. */
    fun fits(s: LocalTrack, artist: String?, h: SongHit): Boolean {
        val t = TracklistMatcher.titleSimilarity(s.title, h.title)
        if (t < 0.8) return false
        if (artist != null && !ReleaseMatcher.isPlaceholderArtist(artist) && !artist.startsWith("Verschiedene")) {
            val a = maxOf(ReleaseMatcher.similarity(artist, h.artist), ReleaseMatcher.similarity(ReleaseMatcher.mainArtist(artist), ReleaseMatcher.mainArtist(h.artist)))
            if (a < 0.6) return false
        }
        return TracklistMatcher.lengthFit(s.durationSec, h.lengthSec) >= 0.55
    }
}
