package app.mymusic.core.artist

import app.mymusic.core.catalog.TitleInfo
import app.mymusic.core.catalog.TitleParser
import app.mymusic.core.text.TextNormalizer

data class ResolverConfig(
    val parser: ParserConfig = ParserConfig(),
    /** Trust OpenSubsonic multi-artist arrays over parsing the display string. */
    val trustStructuredArtists: Boolean = true,
    /** Read "(feat. X)" and "(X Remix)" from titles. */
    val parseTitleCredits: Boolean = true,
    /** Album-artist values meaning "compilation", compared by match key. */
    val compilationAlbumArtists: Set<String> = setOf("Various Artists", "Various", "VA", "Verschiedene Interpreten", "Artistes divers")
        .map { TextNormalizer.matchKey(it) }.toSet(),
    /** Produce fuzzy "possible duplicate" suggestions. They are never applied automatically. */
    val suggestFuzzyDuplicates: Boolean = true,
)

data class CanonicalArtist(
    val id: String,
    val displayName: String,
    val matchKey: String,
    /** Every display spelling seen for this identity (searchable). */
    val names: Set<String>,
    val serverArtistIds: Set<String>,
    val musicBrainzId: String?,
)

data class TrackArtistLink(
    val trackId: String,
    val artistId: String,
    val role: CreditRole,
    val originalCredit: String,
    val parsedName: String,
    val source: EvidenceSource,
    val confidence: Double,
    val status: AssociationStatus,
)

data class AlbumArtistLink(
    val albumId: String,
    val artistId: String,
    val originalCredit: String,
    val source: EvidenceSource,
    val confidence: Double,
)

enum class SuggestionKind { POSSIBLE_DUPLICATE_ARTIST, POSSIBLE_SPLIT, AMBIGUOUS_NAME }

data class ArtistSuggestion(
    val kind: SuggestionKind,
    val artistIds: List<String>,
    val trackIds: List<String>,
    val description: String,
    val confidence: Double,
)

class Resolution(
    val artists: Map<String, CanonicalArtist>,
    val trackLinks: List<TrackArtistLink>,
    val albumLinks: List<AlbumArtistLink>,
    val compilationAlbumIds: Set<String>,
    val titles: Map<String, TitleInfo>,
    val suggestions: List<ArtistSuggestion>,
    private val keyToArtistId: Map<String, String>,
) {
    private val linksByArtist = trackLinks.groupBy { it.artistId }
    private val linksByTrack = trackLinks.groupBy { it.trackId }
    private val albumsByArtist = albumLinks.groupBy { it.artistId }

    val visibleStatuses = setOf(AssociationStatus.CONFIRMED, AssociationStatus.AUTO_ACCEPTED)

    /** Find an artist by any known spelling or alias. */
    fun artistByName(name: String): CanonicalArtist? = keyToArtistId[TextNormalizer.matchKey(name)]?.let { artists[it] }

    fun tracksFor(
        artistId: String,
        roles: Set<CreditRole> = setOf(CreditRole.PRIMARY, CreditRole.FEATURED, CreditRole.REMIXER),
        includeSuggested: Boolean = false,
    ): Set<String> = linksByArtist[artistId].orEmpty()
        .filter { it.role in roles && (includeSuggested || it.status in visibleStatuses) }
        .map { it.trackId }.toSet()

    fun albumsFor(artistId: String): Set<String> = albumsByArtist[artistId].orEmpty().map { it.albumId }.toSet()

    fun linksForTrack(trackId: String, includeSuggested: Boolean = false): List<TrackArtistLink> =
        linksByTrack[trackId].orEmpty().filter { includeSuggested || it.status in visibleStatuses }

    fun artistIdsForTrack(trackId: String, role: CreditRole): Set<String> =
        linksForTrack(trackId).filter { it.role == role }.map { it.artistId }.toSet()

    /** Artists who share at least one track with [artistId], with the shared track count. */
    fun collaborators(artistId: String): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (t in tracksFor(artistId)) {
            linksForTrack(t).map { it.artistId }.toSet().filter { it != artistId }.forEach { counts.merge(it, 1, Int::plus) }
        }
        return counts
    }
}

/**
 * Builds the app's own view of who made what. Pure and deterministic: the same inputs and
 * overrides always yield the same result, so it can be re-run after every sync.
 * See docs/ARTIST_RESOLUTION.md.
 */
class ArtistResolver(
    private val config: ResolverConfig = ResolverConfig(),
    private val external: ExternalArtistKnowledge? = null,
) {
    private val featuredTail = Regex("(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$", RegexOption.IGNORE_CASE)

    fun resolve(
        tracks: List<RawTrack>,
        serverArtists: List<ServerArtistRef>,
        overrides: List<ArtistOverride> = emptyList(),
    ): Resolution {
        val keyCache = HashMap<String, String>()
        val key: (String) -> String = { n -> keyCache.getOrPut(n) { TextNormalizer.matchKey(n) } }

        // ---- Overrides, indexed by stable keys --------------------------------------------------
        val noSplit = overrides.filterIsInstance<ArtistOverride.NoSplit>().map { key(it.credit) }.toSet()
        val forced = overrides.filterIsInstance<ArtistOverride.ForceSplit>().associate { key(it.credit) to it.parts }
        val keepSeparate = overrides.filterIsInstance<ArtistOverride.KeepSeparate>().flatMap { it.serverArtistIds }.toSet()
        val excluded = overrides.filterIsInstance<ArtistOverride.ExcludeTrackArtist>().map { it.trackId to key(it.artistName) }.toSet()
        val additions = overrides.filterIsInstance<ArtistOverride.AddTrackArtist>().groupBy { it.trackId }
        val preferredDisplay = HashMap<String, String>()

        // ---- Which names are attested on their own? ----------------------------------------------
        val attested = HashSet<String>()
        val combinationProbe = CreditParser(NameKnowledge.None, config.parser)
        serverArtists.forEach { attested += key(it.name) }
        tracks.forEach { t ->
            if (t.structuredArtists.size > 1) t.structuredArtists.forEach { attested += key(it.name) }
            // A credit with no list/featuring syntax at all is evidence that the name exists alone.
            listOfNotNull(t.artistCredit, t.albumArtistCredit).forEach { c ->
                val p = combinationProbe.parse(c)
                if (p.accepted.size == 1 && p.suggested.isEmpty() && key(p.accepted[0].name) == key(c)) attested += key(c)
            }
        }
        overrides.forEach { o ->
            when (o) {
                is ArtistOverride.Merge -> o.names.forEach { attested += key(it) }
                is ArtistOverride.Alias -> { attested += key(o.alias); attested += key(o.canonicalName) }
                is ArtistOverride.ForceSplit -> o.parts.forEach { attested += key(it) }
                is ArtistOverride.AddTrackArtist -> attested += key(o.artistName)
                else -> {}
            }
        }
        noSplit.forEach { attested += it }

        val knowledge = object : NameKnowledge {
            override fun isAttested(name: String) = key(name) in attested || external?.isKnownArtist(name) == true
            override fun isProtected(credit: String) = key(credit) in noSplit
            override fun forcedSplit(credit: String) = forced[key(credit)]
        }
        val parser = CreditParser(knowledge, config.parser)

        // ---- Identity tokens and union-find -------------------------------------------------------
        // Same match key => same identity, EXCEPT when MusicBrainz IDs prove they differ, or the user
        // said to keep server entries separate.
        val mbidsByKey = serverArtists.filter { it.musicBrainzId != null }.groupBy { key(it.name) }
            .mapValues { e -> e.value.mapNotNull { it.musicBrainzId }.toSet() }
        val ambiguousKeys = mbidsByKey.filterValues { it.size > 1 }.keys
        fun serverToken(a: ServerArtistRef): String {
            val k = key(a.name)
            return when {
                a.id != null && a.id in keepSeparate -> "$k#sid:${a.id}"
                k in ambiguousKeys -> "$k#mb:${a.musicBrainzId ?: "sid:${a.id}"}"
                else -> k
            }
        }
        val serverTokenById = serverArtists.filter { it.id != null }.associate { it.id!! to serverToken(it) }

        val uf = UnionFind()
        val namesByToken = HashMap<String, MutableMap<String, Int>>()
        val serverIdsByToken = HashMap<String, MutableSet<String>>()
        val mbidByToken = HashMap<String, String>()
        fun seen(token: String, display: String, weight: Int = 1) {
            uf.add(token)
            namesByToken.getOrPut(token) { HashMap() }.merge(display, weight, Int::plus)
        }
        serverArtists.forEach { a ->
            val tok = serverToken(a)
            seen(tok, TextNormalizer.clean(a.name), weight = 3)
            a.id?.let { serverIdsByToken.getOrPut(tok) { mutableSetOf() } += it }
            a.musicBrainzId?.let { mbidByToken[tok] = it }
        }
        overrides.forEach { o ->
            when (o) {
                is ArtistOverride.Merge -> {
                    val toks = o.names.map { key(it) }
                    toks.forEach { uf.add(it) }
                    toks.zipWithNext().forEach { (a, b) -> uf.union(a, b) }
                    toks.forEach { preferredDisplay[it] = TextNormalizer.clean(o.displayName) }
                }
                is ArtistOverride.Alias -> {
                    uf.add(key(o.alias)); uf.add(key(o.canonicalName))
                    uf.union(key(o.canonicalName), key(o.alias))
                    preferredDisplay.putIfAbsent(key(o.canonicalName), TextNormalizer.clean(o.canonicalName))
                    preferredDisplay[key(o.alias)] = preferredDisplay[key(o.canonicalName)]!!
                }
                else -> {}
            }
        }

        /** Token for a name that came from text (not a server artist object). */
        fun nameToken(name: String): String {
            val k = key(name)
            external?.canonicalNameFor(name)?.let { canon ->
                val ck = key(canon)
                if (ck != k) { uf.add(ck); uf.add(k); uf.union(ck, k) }
            }
            return k
        }

        // ---- Per-track resolution ---------------------------------------------------------------
        data class PendingLink(
            val trackId: String, val token: String, val role: CreditRole, val credit: String, val name: String,
            val source: EvidenceSource, val confidence: Double, val status: AssociationStatus,
        )
        val pending = ArrayList<PendingLink>(tracks.size * 2)
        val albumPending = ArrayList<Triple<String, String, Pair<String, Double>>>() // albumId, token, (credit, conf)
        val albumSources = HashMap<Pair<String, String>, EvidenceSource>()
        val compilations = HashSet<String>()
        val titles = HashMap<String, TitleInfo>(tracks.size)
        val suggestions = ArrayList<ArtistSuggestion>()
        val accept = config.parser.autoAcceptThreshold

        for (t in tracks) {
            val credit = TextNormalizer.clean(t.artistCredit.orEmpty())
            val title = TitleParser.parse(t.title)
            titles[t.serverId] = title
            val links = ArrayList<PendingLink>()
            fun link(token: String, display: String, role: CreditRole, src: EvidenceSource, conf: Double, status: AssociationStatus? = null) {
                seen(token, display)
                val st = status ?: if (conf >= accept) AssociationStatus.AUTO_ACCEPTED else AssociationStatus.SUGGESTED
                links += PendingLink(t.serverId, token, role, credit.ifEmpty { display }, display, src, conf, st)
            }

            val structured = t.structuredArtists
            val structuredInformative = config.trustStructuredArtists && structured.isNotEmpty() &&
                (structured.size > 1 || key(structured[0].name) != key(credit) || credit.isEmpty())
            if (structuredInformative) {
                val featuredSection = featuredTail.find(credit)?.groupValues?.get(1)?.let(key) ?: ""
                structured.forEachIndexed { i, a ->
                    val tok = a.id?.let { serverTokenById[it] } ?: nameToken(a.name)
                    val role = if (i > 0 && featuredSection.contains(key(a.name))) CreditRole.FEATURED else CreditRole.PRIMARY
                    link(tok, TextNormalizer.clean(a.name), role, EvidenceSource.SERVER_STRUCTURED, 1.0)
                }
            } else if (credit.isNotEmpty()) {
                val parsed = parser.parse(credit)
                val singleServerArtist = structured.singleOrNull()
                for (p in parsed.accepted) {
                    val tok = if (singleServerArtist != null && parsed.accepted.size == 1 && singleServerArtist.id != null) {
                        serverTokenById[singleServerArtist.id] ?: nameToken(p.name)
                    } else nameToken(p.name)
                    link(tok, p.name, p.role, p.source, p.confidence)
                }
                for (p in parsed.suggested) link(nameToken(p.name), p.name, p.role, p.source, p.confidence, AssociationStatus.SUGGESTED)
                if (parsed.suggested.isNotEmpty()) {
                    suggestions += ArtistSuggestion(
                        SuggestionKind.POSSIBLE_SPLIT, emptyList(), listOf(t.serverId),
                        "\"$credit\" may credit ${parsed.suggested.joinToString(" + ") { "\"${it.name}\"" }}",
                        parsed.suggested.maxOf { it.confidence },
                    )
                }
            }

            if (config.parseTitleCredits) {
                title.featured.forEach { f ->
                    parser.parse(f, CreditRole.FEATURED).accepted.forEach { link(nameToken(it.name), it.name, CreditRole.FEATURED, EvidenceSource.TITLE_PARSE, minOf(0.9, it.confidence)) }
                }
                title.remixers.forEach { r ->
                    parser.parse(r, CreditRole.REMIXER).accepted.forEach { link(nameToken(it.name), it.name, CreditRole.REMIXER, EvidenceSource.TITLE_PARSE, minOf(0.85, it.confidence)) }
                }
            }
            t.contributors.forEach { c ->
                val tok = c.artist.id?.let { serverTokenById[it] } ?: nameToken(c.artist.name)
                link(tok, TextNormalizer.clean(c.artist.name), c.role, EvidenceSource.SERVER_STRUCTURED, 1.0)
            }

            // Album artist(s): attach the album, keep it distinct from track artists.
            val albumCredit = TextNormalizer.clean(t.albumArtistCredit.orEmpty())
            if (t.albumId != null) {
                when {
                    key(albumCredit) in config.compilationAlbumArtists -> compilations += t.albumId
                    t.structuredAlbumArtists.isNotEmpty() && config.trustStructuredArtists -> t.structuredAlbumArtists.forEach { a ->
                        val tok = a.id?.let { serverTokenById[it] } ?: nameToken(a.name)
                        seen(tok, TextNormalizer.clean(a.name))
                        albumPending += Triple(t.albumId, tok, albumCredit.ifEmpty { a.name } to 1.0)
                        albumSources[t.albumId to tok] = EvidenceSource.SERVER_STRUCTURED
                    }
                    albumCredit.isNotEmpty() -> parser.parse(albumCredit, CreditRole.ALBUM_ARTIST).accepted.forEach { p ->
                        val tok = nameToken(p.name)
                        seen(tok, p.name)
                        albumPending += Triple(t.albumId, tok, albumCredit to p.confidence)
                        albumSources.putIfAbsent(t.albumId to tok, p.source)
                    }
                }
            }
            // No track artist at all: fall back to the album artist, with lower confidence.
            if (links.none { it.role == CreditRole.PRIMARY } && albumCredit.isNotEmpty() && key(albumCredit) !in config.compilationAlbumArtists) {
                parser.parse(albumCredit).accepted.forEach { link(nameToken(it.name), it.name, CreditRole.PRIMARY, EvidenceSource.TRACK_AND_ALBUM_FIELDS, 0.75) }
            }

            // User corrections win over everything above.
            additions[t.serverId].orEmpty().forEach { a ->
                link(nameToken(a.artistName), TextNormalizer.clean(a.artistName), a.role, EvidenceSource.USER_OVERRIDE, 1.0, AssociationStatus.CONFIRMED)
            }
            pending += links
        }

        // ---- Build canonical artists ------------------------------------------------------------
        val groups = HashMap<String, MutableList<String>>()
        for (tok in uf.tokens()) groups.getOrPut(uf.find(tok)) { mutableListOf() } += tok
        val artistIdByRoot = HashMap<String, String>()
        val artists = HashMap<String, CanonicalArtist>()
        val keyToArtistId = HashMap<String, String>()
        for ((root, toks) in groups) {
            val repr = toks.minOrNull()!!
            val id = "ar:$repr"
            artistIdByRoot[root] = id
            val nameCounts = HashMap<String, Int>()
            toks.forEach { tk -> namesByToken[tk]?.forEach { (n, c) -> nameCounts.merge(n, c, Int::plus) } }
            val display = toks.firstNotNullOfOrNull { preferredDisplay[it] }
                ?: nameCounts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key
                ?: repr
            val allNames = nameCounts.keys + toks.mapNotNull { preferredDisplay[it] }
            artists[id] = CanonicalArtist(
                id = id, displayName = display, matchKey = key(display), names = allNames.toSet(),
                serverArtistIds = toks.flatMap { serverIdsByToken[it].orEmpty() }.toSet(),
                musicBrainzId = toks.firstNotNullOfOrNull { mbidByToken[it] },
            )
            // Plain keys resolve to this identity unless the key is ambiguous (then it stays unresolved).
            toks.forEach { tk -> if (!tk.contains('#')) keyToArtistId[tk] = id }
            allNames.forEach { n -> if (key(n) !in ambiguousKeys) keyToArtistId.putIfAbsent(key(n), id) }
        }
        fun idOf(token: String) = artistIdByRoot[uf.find(token)]!!

        // Ambiguous names: a text-only credit cannot tell which of several same-named artists it means.
        for (k in ambiguousKeys) {
            val ids = groups.values.flatten().filter { it.startsWith("$k#") }.map(::idOf).distinct()
            val affected = pending.filter { it.token == k }.map { it.trackId }.distinct()
            suggestions += ArtistSuggestion(
                SuggestionKind.AMBIGUOUS_NAME, ids, affected,
                "Several different artists are named \"${artists[ids.first()]?.displayName}\"; text-only credits need confirmation.", 0.5,
            )
        }

        // ---- Finalize links ---------------------------------------------------------------------
        val finalLinks = pending
            .map { p ->
                TrackArtistLink(p.trackId, idOf(p.token), p.role, p.credit, p.name, p.source, p.confidence,
                    if (p.token in ambiguousKeys && p.status != AssociationStatus.CONFIRMED) AssociationStatus.SUGGESTED else p.status)
            }
            .filterNot { l -> excluded.isNotEmpty() && ((l.trackId to artists[l.artistId]!!.matchKey) in excluded || artists[l.artistId]!!.names.any { (l.trackId to key(it)) in excluded }) }
            .groupBy { Triple(it.trackId, it.artistId, it.role) }.values
            .map { g -> g.minWith(compareBy<TrackArtistLink> { it.status.ordinal }.thenBy { it.source.ordinal }.thenByDescending { it.confidence }) }
            .let { links ->
                // A primary artist is not also listed as featured/suggested on the same track.
                val primaries = links.filter { it.role == CreditRole.PRIMARY && it.status != AssociationStatus.SUGGESTED }.map { it.trackId to it.artistId }.toSet()
                links.filterNot { it.role != CreditRole.PRIMARY && it.role != CreditRole.COMPOSER && (it.trackId to it.artistId) in primaries && it.status != AssociationStatus.CONFIRMED }
                    .filterNot { it.status == AssociationStatus.SUGGESTED && (it.trackId to it.artistId) in primaries }
            }
            .sortedWith(compareBy({ it.trackId }, { it.role.ordinal }, { it.artistId }))

        val albumLinks = albumPending.map { (album, tok, cc) ->
            AlbumArtistLink(album, idOf(tok), cc.first, albumSources[album to tok] ?: EvidenceSource.CREDIT_PARSE, cc.second)
        }.distinctBy { it.albumId to it.artistId }

        // Only artists that something actually points at appear in the catalogue.
        val referenced = (finalLinks.map { it.artistId } + albumLinks.map { it.artistId }).toSet()
        val visibleArtists = artists.filterKeys { it in referenced }

        if (config.suggestFuzzyDuplicates) suggestions += fuzzyDuplicates(visibleArtists.values)

        return Resolution(visibleArtists, finalLinks, albumLinks, compilations, titles, suggestions,
            keyToArtistId.filterValues { it in referenced })
    }

    /** Near-identical names ("The Weeknd"/"Weeknd", one-letter typos). Suggestions only, never merged. */
    private fun fuzzyDuplicates(artists: Collection<CanonicalArtist>): List<ArtistSuggestion> {
        val out = ArrayList<ArtistSuggestion>()
        val byLoose = artists.groupBy { TextNormalizer.looseKey(it.displayName) }
        byLoose.values.filter { it.size > 1 && it.map { a -> a.matchKey }.toSet().size > 1 }.forEach { g ->
            if (g.mapNotNull { it.musicBrainzId }.toSet().size <= 1)
                out += ArtistSuggestion(SuggestionKind.POSSIBLE_DUPLICATE_ARTIST, g.map { it.id }, emptyList(),
                    "Possibly the same artist: ${g.joinToString(" / ") { it.displayName }}", 0.7)
        }
        // Deletion-neighbourhood candidates (SymSpell idea): two keys within edit distance 1 share a
        // one-deletion variant. Near-linear, unlike comparing every pair inside a prefix block.
        val buckets = HashMap<String, MutableList<CanonicalArtist>>()
        for (a in artists) {
            val k = a.matchKey
            if (TextNormalizer.typoTolerance(k.length) == 0) continue
            val variants = HashSet<String>().apply { add(k); for (i in k.indices) add(k.removeRange(i, i + 1)) }
            variants.forEach { v -> buckets.getOrPut(v) { mutableListOf() } += a }
        }
        val seenPairs = HashSet<Pair<String, String>>()
        for (group in buckets.values) {
            if (group.size < 2 || group.size > 50) continue // huge buckets are noise, not typos
            for (i in group.indices) for (j in i + 1 until group.size) {
                val a = group[i]; val b = group[j]
                if (a.matchKey == b.matchKey) continue
                val pair = if (a.id < b.id) a.id to b.id else b.id to a.id
                if (!seenPairs.add(pair)) continue
                if (a.musicBrainzId != null && b.musicBrainzId != null && a.musicBrainzId != b.musicBrainzId) continue
                val tol = TextNormalizer.typoTolerance(minOf(a.matchKey.length, b.matchKey.length))
                val d = TextNormalizer.editDistance(a.matchKey, b.matchKey, tol)
                if (d in 1..tol) out += ArtistSuggestion(SuggestionKind.POSSIBLE_DUPLICATE_ARTIST, listOf(a.id, b.id), emptyList(),
                    "Similar names: \"${a.displayName}\" and \"${b.displayName}\"", 0.5)
            }
        }
        return out
    }
}

internal class UnionFind {
    private val parent = LinkedHashMap<String, String>()
    fun add(x: String) { parent.putIfAbsent(x, x) }
    fun find(x: String): String {
        add(x)
        var r = x
        while (parent[r] != r) r = parent[r]!!
        var c = x
        while (parent[c] != r) { val n = parent[c]!!; parent[c] = r; c = n }
        return r
    }
    fun union(a: String, b: String) {
        val ra = find(a); val rb = find(b)
        if (ra == rb) return
        // Deterministic: the lexicographically smaller root wins.
        if (ra < rb) parent[rb] = ra else parent[ra] = rb
    }
    fun tokens(): Set<String> = parent.keys.toSet()
}
