package app.mymusic.core.recommend

import app.mymusic.core.artist.CanonicalArtist
import app.mymusic.core.text.TextNormalizer

/**
 * Exactly what may leave the device when the user has opted in to an external AI provider.
 * The request text plus short vocabularies so the model can use the user's own words.
 * Never: audio, lyrics, listening history, file paths, credentials or the full library.
 */
data class AiRequestEnvelope(
    val requestText: String,
    /** Genre names present in the library (bounded). */
    val genreVocabulary: List<String>,
    /** Only artist names the user typed that matched the library, plus the current track's artists. */
    val mentionedArtists: List<String>,
    /** Compact, anonymous summary: number of tracks per decade and per genre. No titles, no history. */
    val librarySummary: String = "",
    /** Today's date (ISO), so "aktuell" or "letztes Jahr" can be interpreted. */
    val today: String = "",
    /** "Artist – Title" of the current track, only when the request refers to it ("wie das hier"). */
    val currentTrack: String? = null,
    /** Only for on-device models: main artists of the library with genre and language, e.g. "Apache 207 (hiphop, de)". */
    val artistHints: List<String> = emptyList(),
    /** Only for on-device models: learned from your ratings, e.g. "Ludovico Einaudi passt nicht bei „fokus“". */
    val learned: List<String> = emptyList(),
)

/** What the provider must return (decoded from JSON by the provider adapter in the app layer). */
data class AiSpecDraft(
    val title: String?,
    val artists: List<String> = emptyList(),
    val excludeArtists: List<String> = emptyList(),
    val genres: Map<String, Double> = emptyMap(),
    val genreQuotas: Boolean = false,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val durationMinutes: Int? = null,
    val familiarity: Double? = null,
    val variety: Double? = null,
    val energy: String? = null,
    val curve: String? = null,
    val mode: String? = null,
    /** Artists the model thinks fit; only those that exist in the library are used (as a preference). */
    val suggestedArtists: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    /** Genres to favour without excluding others. */
    val preferGenres: List<String> = emptyList(),
    val preferPopular: Boolean? = null,
    /** One short sentence for the user: how the request was understood. */
    val explanation: String? = null,
)

interface AiProvider {
    val displayName: String
    /** Runs on the device: nothing leaves the phone, so it may see artist names (much better answers). */
    val isLocal: Boolean get() = false
    /** Blocking call; the app invokes it off the main thread with a timeout. */
    fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft
}

data class AiConsent(val granted: Boolean, val providerName: String?)

/**
 * Uses the AI only to *interpret* a request. The draft is validated against the local catalogue:
 * artists and genres that do not exist in the library are dropped and reported, so the AI can
 * never add songs that are not in the collection. Any failure falls back to the local parser.
 */
class AssistedIntentInterpreter(
    private val local: LocalIntentParser,
    private val catalog: Catalog,
    private val artists: Collection<CanonicalArtist>,
    private val provider: AiProvider?,
    /** What was learned from your ratings — only shared with on-device models. */
    private val taste: TasteProfile? = null,
    private val consent: () -> AiConsent,
) {
    fun interpret(text: String, ctx: IntentContext): IntentResult {
        val localResult = local.parse(text, ctx)
        val c = consent()
        if (provider == null || !c.granted) return localResult
        if (localResult.kind == IntentKind.CLARIFY || localResult.kind == IntentKind.ARTIST_RECOMMENDATIONS) return localResult

        val envelope = buildEnvelope(text, localResult, ctx)
        val draft = try { provider.draftSpec(envelope) } catch (e: Exception) {
            return localResult.copy(interpretation = localResult.interpretation + "KI nicht erreichbar (${e.message?.take(140) ?: e.javaClass.simpleName}); auf dem Gerät interpretiert")
        }
        return validate(draft, localResult, ctx)
    }

    fun buildEnvelope(text: String, localResult: IntentResult, ctx: IntentContext): AiRequestEnvelope {
        val mentioned = (localResult.spec?.artistIds.orEmpty() + localResult.spec?.seedArtistIds.orEmpty() +
            ctx.currentTrackId?.let { catalog.byId[it]?.primaryArtistIds }.orEmpty())
            .mapNotNull { id -> artists.firstOrNull { it.id == id }?.displayName }.distinct()
        val decades = catalog.sortedYears.groupBy { it / 10 * 10 }.toSortedMap().entries.joinToString { (d, ys) -> "${d}er: ${ys.size}" }
        val genres = catalog.tracks.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(60)
            .joinToString { "${it.key}: ${it.value}" }
        val summary = "Titel gesamt: ${catalog.tracks.size}. Jahrzehnte (Titel): $decades. Genres (Titel): $genres."
        val today = java.time.Instant.ofEpochMilli(ctx.nowMs).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
        val refersToCurrent = Regex("this|that|dies|das hier|wie das|davon|aktuellen", RegexOption.IGNORE_CASE).containsMatchIn(text)
        val current = if (!refersToCurrent) null else ctx.currentTrackId?.let { catalog.byId[it] }?.let { t ->
            (t.primaryArtistIds.mapNotNull { id -> artists.firstOrNull { it.id == id }?.displayName }.joinToString(", ") + " – " + t.title)
        }
        // On the device nothing leaves the phone: give the model the artists you actually have, most present first.
        val hints = if (provider?.isLocal != true) emptyList() else {
            val byId = artists.associateBy { it.id }
            catalog.byArtist.entries.sortedByDescending { it.value.size }.take(150).mapNotNull { (id, tracks) ->
                val name = byId[id]?.displayName ?: return@mapNotNull null
                val genre = tracks.flatMap { it.genres }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                val lang = catalog.artistLanguage[id]
                val years = tracks.mapNotNull { it.year }.let { y -> if (y.isEmpty()) null else if (y.min() == y.max()) "${y.min()}" else "${y.min()}–${y.max()}" }
                name + listOfNotNull(genre, lang, years).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }
            }
        }
        val learned = if (provider?.isLocal != true || taste == null) emptyList() else {
            val byId = artists.associateBy { it.id }
            taste.learnedNotes({ id -> byId[id]?.displayName })
        }
        return AiRequestEnvelope(text.take(500), catalog.genreKeys.sorted().take(200), mentioned, summary, today, current, hints, learned)
    }

    private fun validate(d: AiSpecDraft, localResult: IntentResult, ctx: IntentContext): IntentResult {
        val notes = mutableListOf<String>()
        val byKey = HashMap<String, CanonicalArtist>()
        artists.forEach { a -> a.names.forEach { byKey.putIfAbsent(TextNormalizer.matchKey(it), a) } }
        fun resolve(names: List<String>): List<CanonicalArtist> = names.mapNotNull { n ->
            byKey[TextNormalizer.matchKey(n)] ?: run { notes += "\"$n\" ist nicht in deiner Bibliothek und wurde weggelassen"; null }
        }
        val inc = resolve(d.artists)
        val exc = resolve(d.excludeArtists)
        val genres = d.genres.mapKeys { GenreVocabulary.key(it.key) }.filter { (g, _) ->
            val ok = catalog.genreKeys.any { GenreVocabulary.matches(g, it) }
            if (!ok) notes += "Keine Musik im Genre \"$g\" in deiner Bibliothek"
            ok
        }
        val suggested = d.suggestedArtists.mapNotNull { n -> byKey[TextNormalizer.matchKey(n)] }.distinctBy { it.id }
        if (d.suggestedArtists.isNotEmpty()) notes += "Vorgeschlagene Künstler aus deiner Bibliothek: " +
            (suggested.joinToString { it.displayName }.ifEmpty { "keine davon vorhanden" })
        val base = localResult.spec ?: PlaylistSpec(title = d.title ?: "Mix")
        val thisYear = java.time.Instant.ofEpochMilli(ctx.nowMs).atZone(java.time.ZoneOffset.UTC).year
        val years = when {
            d.yearFrom != null && d.yearTo != null && d.yearFrom <= d.yearTo -> d.yearFrom..d.yearTo
            d.yearFrom != null -> d.yearFrom..thisYear
            d.yearTo != null -> 1900..d.yearTo
            else -> base.yearRange
        }
        val mode = d.mode?.let { m -> MixMode.entries.firstOrNull { it.name.equals(m, true) } } ?: base.mode
        val spec = base.copy(
            title = d.title?.take(80) ?: base.title,
            mode = mode,
            artistIds = if (mode == MixMode.ARTIST_RADIO || mode == MixMode.COLLABORATIONS) emptySet() else inc.map { it.id }.toSet().ifEmpty { base.artistIds },
            seedArtistIds = if (mode == MixMode.ARTIST_RADIO || mode == MixMode.COLLABORATIONS) inc.map { it.id }.ifEmpty { base.seedArtistIds } else base.seedArtistIds,
            excludeArtistIds = base.excludeArtistIds + exc.map { it.id },
            genreWeights = genres.ifEmpty { base.genreWeights },
            genreQuotas = if (genres.isNotEmpty()) d.genreQuotas else base.genreQuotas,
            yearRange = years,
            artistBoosts = base.artistBoosts + suggested.associate { it.id to 1.6 },
            keywords = (base.keywords + d.keywords.map { it.trim() }.filter { it.length >= 3 }).toSet(),
            preferPopular = d.preferPopular ?: base.preferPopular,
            preferGenres = base.preferGenres + d.preferGenres.map { GenreVocabulary.key(it) }.map { GenreVocabulary.synonyms[it] ?: it }.filter { it.isNotEmpty() },
            targetDurationSec = d.durationMinutes?.takeIf { it in 1..1440 }?.times(60) ?: base.targetDurationSec,
            familiarity = d.familiarity?.coerceIn(0.0, 1.0) ?: base.familiarity,
            variety = d.variety?.coerceIn(0.0, 1.0) ?: base.variety,
            // A mood with a limit (sleep, relax) stays calm, whatever the model says.
            energyPreference = if (base.maxEnergy != null) EnergyPreference.LOW
                else d.energy?.let { e -> EnergyPreference.entries.firstOrNull { it.name.equals(e, true) } } ?: base.energyPreference,
            energyCurve = d.curve?.let { e -> EnergyCurve.entries.firstOrNull { it.name.equals(e, true) } } ?: base.energyCurve,
        )
        return IntentResult(IntentKind.PLAYLIST, spec, listOfNotNull("Interpretiert mit ${provider?.displayName}", d.explanation?.take(300)) + notes)
    }
}
