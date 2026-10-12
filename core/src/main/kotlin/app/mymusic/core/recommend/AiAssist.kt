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
)

interface AiProvider {
    val displayName: String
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
    private val consent: () -> AiConsent,
) {
    fun interpret(text: String, ctx: IntentContext): IntentResult {
        val localResult = local.parse(text, ctx)
        val c = consent()
        if (provider == null || !c.granted) return localResult
        if (localResult.kind == IntentKind.CLARIFY || localResult.kind == IntentKind.ARTIST_RECOMMENDATIONS) return localResult

        val envelope = buildEnvelope(text, localResult, ctx)
        val draft = try { provider.draftSpec(envelope) } catch (e: Exception) {
            return localResult.copy(interpretation = localResult.interpretation + "KI nicht erreichbar (${e.javaClass.simpleName}); auf dem Gerät interpretiert")
        }
        return validate(draft, localResult, ctx)
    }

    fun buildEnvelope(text: String, localResult: IntentResult, ctx: IntentContext): AiRequestEnvelope {
        val mentioned = (localResult.spec?.artistIds.orEmpty() + localResult.spec?.seedArtistIds.orEmpty() +
            ctx.currentTrackId?.let { catalog.byId[it]?.primaryArtistIds }.orEmpty())
            .mapNotNull { id -> artists.firstOrNull { it.id == id }?.displayName }.distinct()
        return AiRequestEnvelope(text.take(500), catalog.genreKeys.sorted().take(200), mentioned)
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
        val base = localResult.spec ?: PlaylistSpec(title = d.title ?: "Mix")
        val mode = d.mode?.let { m -> MixMode.entries.firstOrNull { it.name.equals(m, true) } } ?: base.mode
        val spec = base.copy(
            title = d.title?.take(80) ?: base.title,
            mode = mode,
            artistIds = if (mode == MixMode.ARTIST_RADIO || mode == MixMode.COLLABORATIONS) emptySet() else inc.map { it.id }.toSet().ifEmpty { base.artistIds },
            seedArtistIds = if (mode == MixMode.ARTIST_RADIO || mode == MixMode.COLLABORATIONS) inc.map { it.id }.ifEmpty { base.seedArtistIds } else base.seedArtistIds,
            excludeArtistIds = base.excludeArtistIds + exc.map { it.id },
            genreWeights = genres.ifEmpty { base.genreWeights },
            genreQuotas = if (genres.isNotEmpty()) d.genreQuotas else base.genreQuotas,
            yearRange = if (d.yearFrom != null && d.yearTo != null && d.yearFrom <= d.yearTo) d.yearFrom..d.yearTo else base.yearRange,
            targetDurationSec = d.durationMinutes?.takeIf { it in 1..1440 }?.times(60) ?: base.targetDurationSec,
            familiarity = d.familiarity?.coerceIn(0.0, 1.0) ?: base.familiarity,
            variety = d.variety?.coerceIn(0.0, 1.0) ?: base.variety,
            energyPreference = d.energy?.let { e -> EnergyPreference.entries.firstOrNull { it.name.equals(e, true) } } ?: base.energyPreference,
            energyCurve = d.curve?.let { e -> EnergyCurve.entries.firstOrNull { it.name.equals(e, true) } } ?: base.energyCurve,
        )
        return IntentResult(IntentKind.PLAYLIST, spec, listOf("Interpretiert mit ${provider?.displayName}") + notes)
    }
}
