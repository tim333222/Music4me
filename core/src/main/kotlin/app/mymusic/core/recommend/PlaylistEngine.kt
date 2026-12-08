package app.mymusic.core.recommend

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import app.mymusic.core.text.TextNormalizer
import kotlin.random.Random

data class Similarity(val score: Double, val reasons: List<String>)

data class RelatedArtist(val artistId: String, val score: Double, val reasons: List<String>)

/**
 * Local, offline, explainable recommendation engine. It only ever returns tracks that exist in
 * [catalog]; it never invents songs. Every playlist comes with the criteria actually applied.
 */
class PlaylistEngine(
    private val catalog: Catalog,
    private val taste: TasteProfile,
    private val artistName: (String) -> String = { it },
) {
    private val day = 86_400_000L

    // ---------------------------------------------------------------- similarity

    fun similarity(a: CatalogTrack, b: CatalogTrack): Similarity {
        if (a.id == b.id) return Similarity(1.0, listOf("same track"))
        var s = 0.0
        val r = mutableListOf<String>()
        val shared = a.artistIds intersect b.artistIds
        if (shared.isNotEmpty()) { s += 0.35; r += "ebenfalls von ${shared.joinToString { artistName(it) }}" }
        else {
            val collab = a.artistIds.firstOrNull { x -> catalog.collaborators[x].orEmpty().any { it in b.artistIds } }
            if (collab != null) { s += 0.2; r += "${artistName(collab)} hat mit ${b.artistIds.filter { it in catalog.collaborators[collab].orEmpty() }.joinToString { artistName(it) }} gearbeitet" }
        }
        val (ga, aInferred) = catalog.effectiveGenres(a)
        val (gb, bInferred) = catalog.effectiveGenres(b)
        if (ga.isNotEmpty() && gb.isNotEmpty()) {
            val keys = ga.keys + gb.keys
            val inter = keys.sumOf { min(ga[it] ?: 0.0, gb[it] ?: 0.0) }
            val union = keys.sumOf { max(ga[it] ?: 0.0, gb[it] ?: 0.0) }
            val j = if (union > 0) inter / union else 0.0
            if (j > 0) {
                s += 0.25 * j
                if (j >= 0.3) r += "gleiches Genre ${(ga.keys intersect gb.keys).firstOrNull() ?: ""}".trim() + if (aInferred || bInferred) " (vom Künstler abgeleitet)" else ""
            }
        }
        if (a.year != null && b.year != null) {
            val p = max(0.0, 1 - abs(a.year - b.year) / 10.0)
            s += 0.1 * p
            if (abs(a.year - b.year) <= 3) r += "gleiche Ära (${b.year})"
        }
        if (a.bpm != null && b.bpm != null) {
            val d = minOf(abs(a.bpm - b.bpm).toDouble(), abs(a.bpm - b.bpm * 2.0), abs(a.bpm * 2.0 - b.bpm))
            val p = max(0.0, 1 - d / 20.0)
            s += 0.1 * p
            if (d <= 6) r += "ähnliches Tempo (${b.bpm} BPM)"
        }
        if (a.albumId != null && a.albumId == b.albumId) s += 0.05
        return Similarity(s.coerceIn(0.0, 1.0), r)
    }

    fun relatedArtists(artistId: String, limit: Int = 10): List<RelatedArtist> {
        val mine = catalog.artistGenres[artistId].orEmpty()
        val candidates = (catalog.collaborators[artistId].orEmpty() + catalog.byArtist.keys).toSet() - artistId
        return candidates.mapNotNull { other ->
            val reasons = mutableListOf<String>()
            var s = 0.0
            val collabCount = catalog.byArtist[artistId].orEmpty().count { other in it.artistIds || other in it.remixerArtistIds }
            if (collabCount > 0) { s += 0.5 + 0.1 * min(collabCount, 5); reasons += "$collabCount gemeinsame${if (collabCount > 1) "" else "r"} Titel" }
            val theirs = catalog.artistGenres[other].orEmpty()
            if (mine.isNotEmpty() && theirs.isNotEmpty()) {
                val overlap = (mine.keys intersect theirs.keys).sumOf { min(mine[it]!!, theirs[it]!!) }
                if (overlap >= 0.3) { s += 0.4 * overlap; reasons += "ähnliche Genres (${(mine.keys intersect theirs.keys).take(2).joinToString()})" }
            }
            if (s <= 0.15) null else {
                val aff = taste.artistAffinity(other)
                if (aff > 0.3) reasons += "hörst du oft"
                RelatedArtist(other, s + 0.1 * aff, reasons)
            }
        }.sortedByDescending { it.score }.take(limit)
    }

    /** Artists in the library the user barely plays but whose music resembles their favourites. */
    fun artistDiscoveries(limit: Int = 10): List<RelatedArtist> {
        val favourites = taste.topArtists(15)
        if (favourites.isEmpty()) return emptyList()
        val scores = HashMap<String, Pair<Double, MutableSet<String>>>()
        favourites.forEach { f ->
            relatedArtists(f, 25).forEach { ra ->
                if (taste.artistAffinity(ra.artistId) < 0.2 && ra.artistId !in favourites) {
                    val cur = scores[ra.artistId] ?: (0.0 to mutableSetOf())
                    cur.second += "verwandt mit ${artistName(f)}: ${ra.reasons.firstOrNull() ?: ""}"
                    scores[ra.artistId] = (cur.first + ra.score) to cur.second
                }
            }
        }
        return scores.entries.sortedByDescending { it.value.first }.take(limit).map { RelatedArtist(it.key, it.value.first, it.value.second.toList()) }
    }

    // ---------------------------------------------------------------- generation

    private class Scored(val t: CatalogTrack, val score: Double, val reasons: List<String>, val bucket: String?, val tier: Int)

    /**
     * Builds the playlist. If a country filter finds nothing (the origin of your artists isn't known yet), the
     * playlist is built without it — and says so, instead of coming back empty.
     */
    fun generate(spec: PlaylistSpec): GeneratedPlaylist {
        var r = generateByCountry(spec)
        val limit = spec.maxEnergy ?: return r
        // Too little music whose calm is known: widen the limit a little — and say so, never fill up with party songs.
        if (r.trackIds.size < MIN_MOOD_TRACKS) for (step in listOf(0.12, 0.24)) {
            val wider = generateByCountry(spec.copy(maxEnergy = limit + step))
            if (wider.trackIds.size > r.trackIds.size) r = wider.copy(warnings = wider.warnings +
                "Wenig nachweislich ruhige Musik erkannt – etwas weiter gefasst. Tipp: „Sammlung prüfen“ ergänzt Genres über MusicBrainz.")
            if (r.trackIds.size >= MIN_MOOD_TRACKS) break
        }
        return r
    }

    private fun generateByCountry(spec: PlaylistSpec): GeneratedPlaylist {
        val r = generateFiltered(spec)
        if (spec.countries.isEmpty() || r.trackIds.isNotEmpty()) return r
        val loose = generateFiltered(spec.copy(countries = emptySet()))
        return loose.copy(warnings = loose.warnings + "Bei keinem passenden Künstler ist die Herkunft bekannt – „Sammlung prüfen“ lernt sie über MusicBrainz.")
    }

    private fun generateFiltered(spec: PlaylistSpec): GeneratedPlaylist {
        val warnings = mutableListOf<String>()
        val explain = mutableListOf<String>()
        val now = taste.nowMs
        val seeds = spec.seedTrackIds.mapNotNull { catalog.byId[it] }
        val seedArtistIds = (spec.seedArtistIds + seeds.flatMap { it.primaryArtistIds }).toSet()
        val requestedGenres = spec.genreWeights.filterValues { it > 0 }.keys
        val ctxKey = contextKey(spec) // theme of this playlist (for learned ratings)

        // ---- Hard filters
        var undatedSkipped = 0
        var recentSkipped = 0
        var inferredGenreUsed = 0
        val genreBucket = HashMap<String, String?>()
        var pool = catalog.tracks.filter { t ->
            if (!t.available || t.id in spec.excludeTrackIds) return@filter false
            if (t.artistIds.any { it in spec.excludeArtistIds } || t.artistIds.any { spec.artistBoosts[it] == 0.0 }) return@filter false
            if (spec.artistIds.isNotEmpty() && t.artistIds.none { it in spec.artistIds }) return@filter false
            spec.yearRange?.let { yr ->
                if (t.year == null) { undatedSkipped++; return@filter false }
                if (t.year !in yr) return@filter false
            }
            spec.excludePlayedWithinMs?.let { w -> if (taste.playedWithin(t.id, w)) { recentSkipped++; return@filter false } }
            if (spec.excludeSeedArtists && t.artistIds.any { it in seedArtistIds }) return@filter false
            if (spec.requireVersionTags.isNotEmpty() && t.versionTags.none { it in spec.requireVersionTags } && t.remixerArtistIds.isEmpty()) return@filter false
            if (spec.baseTitleKey != null && t.baseTitleKey != spec.baseTitleKey) return@filter false
            if (spec.language != null && catalog.languageOf(t) != spec.language) return@filter false
            if (spec.excludeLanguages.isNotEmpty() && catalog.languageOf(t) in spec.excludeLanguages) return@filter false
            if (spec.countries.isNotEmpty() && t.primaryArtistIds.none { catalog.artistCountryById[it] in spec.countries }) return@filter false
            // You said "passt nicht" (here or in general): not again — unless you asked for exactly this song.
            if (t.id !in spec.seedTrackIds && taste.feedbackFor(t.id, ctxKey) < 0) return@filter false
            if (spec.excludeGenres.isNotEmpty() && t.genres.any { g -> spec.excludeGenres.any { x -> x == g || GenreVocabulary.matches(x, g) } }) return@filter false
            if (spec.keywords.isNotEmpty()) {
                val hay = TextNormalizer.matchKey(t.title + " " + (t.albumTitle ?: "")) + " " + t.genres.joinToString(" ")
                if (spec.keywords.none { k -> hay.contains(TextNormalizer.matchKey(k)) }) return@filter false
            }
            // A mood request filters, it doesn't just nudge: no hard techno in a sleep mix, however loved it is.
            spec.maxEnergy?.let { limit -> val e = catalog.energy(t) ?: return@filter false; if (e.value > limit) return@filter false }
            catalog.energy(t)?.let { e ->
                if (spec.energyPreference == EnergyPreference.LOW && e.value > 0.55) return@filter false
                if (spec.energyPreference == EnergyPreference.HIGH && e.value < 0.45) return@filter false
            }
            if (requestedGenres.isNotEmpty()) {
                val (eg, inferred) = catalog.effectiveGenres(t)
                val best = requestedGenres.maxByOrNull { rg -> eg.filterKeys { GenreVocabulary.matches(rg, it) }.values.maxOrNull() ?: 0.0 }
                val w = best?.let { rg -> eg.filterKeys { GenreVocabulary.matches(rg, it) }.values.maxOrNull() } ?: 0.0
                if (w <= 0.0) return@filter false
                if (inferred) inferredGenreUsed++
                genreBucket[t.id] = best
            }
            when (spec.mode) {
                MixMode.REDISCOVER -> isRediscoverable(t)
                MixMode.FORGOTTEN_GEMS -> isForgottenGem(t)
                MixMode.DEEP_CUTS -> isDeepCut(t)
                MixMode.COLLABORATIONS -> seedArtistIds.any { it in t.artistIds || it in t.remixerArtistIds } && (t.artistIds + t.remixerArtistIds).size > 1
                MixMode.TRACK_RADIO, MixMode.ARTIST_RADIO -> t.id !in spec.seedTrackIds || t.id in spec.pinnedTrackIds
                else -> true
            }
        }
        val pinned = spec.pinnedTrackIds.mapNotNull { catalog.byId[it] }.filter { it.available }

        if (pool.isEmpty() && pinned.isEmpty()) {
            warnings += "Nichts in deiner Bibliothek passt zu diesen Kriterien." + suggestionsForEmpty(spec, undatedSkipped, recentSkipped)
            return GeneratedPlaylist(spec, emptyList(), 0, describe(spec, emptyList(), undatedSkipped, recentSkipped, inferredGenreUsed, genreBucket), emptyMap(), warnings)
        }

        // ---- Scoring
        val scored = pool.map { score(it, spec, seeds, seedArtistIds, genreBucket[it.id], ctxKey) }

        // ---- Selection
        val avgDur = pool.map { it.durationSec }.filter { it > 0 }.average().takeIf { !it.isNaN() } ?: 210.0
        val expectedCount = spec.targetDurationSec?.let { ceil(it / avgDur).toInt() }?.coerceAtMost(spec.maxTracks * 3) ?: spec.maxTracks
        val singleArtistRequest = spec.artistIds.size == 1 || spec.mode == MixMode.COLLABORATIONS || spec.baseTitleKey != null
        val perArtistCap = when {
            singleArtistRequest -> Int.MAX_VALUE
            spec.artistIds.isNotEmpty() -> ceil(expectedCount.toDouble() / spec.artistIds.size).toInt() + 1
            else -> max(2, (expectedCount * 0.15).roundToInt())
        }
        val tol = spec.targetDurationSec?.let { max(90, (it * 0.03).roundToInt()) }
        val rnd = Random(spec.randomSeed)
        val chosen = mutableListOf<Scored>()
        val artistCount = HashMap<String, Int>()
        var total = 0
        // Sorted once. Each step only inspects a bounded window of the best remaining candidates: diversity
        // penalties can lower a score by at most 0.75, so anything far outside the window cannot win.
        val remaining = scored.sortedByDescending { it.score }.toMutableList()

        pinned.forEach { p ->
            chosen += Scored(p, 99.0, listOf("von dir angepinnt"), genreBucket[p.id], 0)
            total += p.durationSec
            p.primaryArtistIds.forEach { artistCount.merge(it, 1, Int::plus) }
            remaining.removeAll { it.t.id == p.id }
        }
        val positiveWeights = spec.genreWeights.filterValues { it > 0 && it.isFinite() }
        val weightSum = positiveWeights.values.sum()
        val quotas = if (spec.genreQuotas && positiveWeights.isNotEmpty() && weightSum > 0) {
            positiveWeights.mapValues { it.value / weightSum }
        } else emptyMap()
        val k = 1 + (spec.variety * 7).roundToInt()
        val window = max(64, k * 8)

        while (remaining.isNotEmpty()) {
            if (spec.targetDurationSec == null && chosen.size >= spec.maxTracks) break
            if (spec.targetDurationSec != null && total >= spec.targetDurationSec - tol!!) break
            var seq: Sequence<Scored> = remaining.asSequence()
            if (quotas.isNotEmpty()) {
                val shareOf = { g: String -> chosen.filter { it.bucket == g }.sumOf { it.t.durationSec }.toDouble() / max(1, total) }
                val needed = quotas.entries.sortedByDescending { it.value - shareOf(it.key) }.map { it.key }
                val g = needed.firstOrNull { b -> remaining.any { it.bucket == b } }
                if (g != null) seq = seq.filter { it.bucket == g }
            }
            if (spec.targetDurationSec != null) {
                val limit = spec.targetDurationSec + tol!! - total
                seq = seq.filter { it.t.durationSec <= limit }
            }
            val underCap = seq.filter { c -> c.t.primaryArtistIds.none { (artistCount[it] ?: 0) >= perArtistCap } }.take(window).toList()
            val candidates = underCap.ifEmpty { seq.take(window).toList() }
            if (candidates.isEmpty()) break
            val recentArtists = chosen.takeLast(2).flatMap { it.t.primaryArtistIds }.toSet()
            val lastAlbum = chosen.lastOrNull()?.t?.albumId
            val adjusted = candidates.map { c ->
                var s = c.score
                // Subtractive penalties: a multiplicative one would *raise* negative scores.
                if (!singleArtistRequest && c.t.primaryArtistIds.any { it in recentArtists }) s -= 0.5
                if (lastAlbum != null && c.t.albumId == lastAlbum && spec.mode != MixMode.DEEP_CUTS) s -= 0.25
                c to s
            }.sortedByDescending { it.second }
            val top = adjusted.take(k)
            val minS = top.minOf { it.second }
            val weights = top.map { val d = it.second - minS + 0.05; d * d }
            var x = rnd.nextDouble() * weights.sum()
            var pick = top.last().first
            for ((i, w) in weights.withIndex()) { x -= w; if (x <= 0) { pick = top[i].first; break } }
            chosen += pick
            total += pick.t.durationSec
            pick.t.primaryArtistIds.forEach { artistCount.merge(it, 1, Int::plus) }
            remaining.remove(pick)
        }

        // ---- Duration fitting: greedy picking can strand a gap no remaining track fits. Repair it with
        // the single add or swap that lands closest to the target while losing the least score.
        if (spec.targetDurationSec != null) {
            val target = spec.targetDurationSec
            val pool2 = remaining.take(300)
            repeat(4) {
                if (abs(total - target) <= tol!!) return@repeat
                var bestMove: Triple<Scored?, Scored, Double>? = null // (removed, added, cost)
                for (add in pool2) {
                    if (add in chosen) continue
                    val capOk = { removed: Scored? -> add.t.primaryArtistIds.none { a -> (artistCount[a] ?: 0) - (if (removed?.t?.primaryArtistIds?.contains(a) == true) 1 else 0) >= perArtistCap } }
                    if (total < target && capOk(null)) {
                        val nt = total + add.t.durationSec
                        val cost = abs(nt - target) * 1.0 - add.score
                        if (abs(nt - target) <= tol && (bestMove == null || cost < bestMove.third)) bestMove = Triple(null, add, cost)
                    }
                    for (rem in chosen) {
                        if (rem.score == 99.0 || !capOk(rem)) continue
                        val nt = total - rem.t.durationSec + add.t.durationSec
                        if (abs(nt - target) > tol) continue
                        val cost = abs(nt - target) + (rem.score - add.score) * 60
                        if (bestMove == null || cost < bestMove.third) bestMove = Triple(rem, add, cost)
                    }
                }
                val mv = bestMove ?: return@repeat
                mv.first?.let { r -> chosen.remove(r); total -= r.t.durationSec; r.t.primaryArtistIds.forEach { a -> artistCount.merge(a, -1, Int::plus) }; remaining += r }
                chosen += mv.second; total += mv.second.t.durationSec
                mv.second.t.primaryArtistIds.forEach { a -> artistCount.merge(a, 1, Int::plus) }
                remaining.remove(mv.second)
            }
        }

        // ---- Ordering
        val ordered = order(chosen, spec, warnings)

        // ---- Honest reporting
        if (spec.targetDurationSec != null) {
            val diff = total - spec.targetDurationSec
            if (abs(diff) > (tol ?: 90)) warnings += "Nur ${fmt(total)} passende Musik gefunden (gewünscht: ${fmt(spec.targetDurationSec)})."
        } else if (ordered.size < min(spec.maxTracks, 10)) {
            warnings += "Nur ${ordered.size} Titel passen – lockere einen Filter für einen längeren Mix."
        }
        if (quotas.isNotEmpty()) {
            val achieved = quotas.keys.joinToString { g -> "$g ${(100.0 * ordered.filter { genreBucket[it.id] == g }.sumOf { it.durationSec } / max(1, total)).roundToInt()}%" }
            explain += "Erreichte Genre-Mischung: $achieved"
        }
        explain.addAll(0, describe(spec, ordered, undatedSkipped, recentSkipped, inferredGenreUsed, genreBucket))
        if ((spec.energyPreference != EnergyPreference.NONE || spec.energyCurve != EnergyCurve.NONE) && ordered.isNotEmpty()) {
            val fromGenre = ordered.count { catalog.energy(it)?.source == EnergySource.GENRE }
            if (fromGenre * 2 > ordered.size) explain += "Energie aus den Genres geschätzt, weil Tempo-Daten (BPM) fehlen"
        }
        val reasons = chosen.associate { it.t.id to it.reasons }
        return GeneratedPlaylist(spec, ordered.map { it.id }, total, explain, reasons, warnings)
    }

    /** Album in its intended order, optionally continuing into similar music. */
    fun albumJourney(albumId: String, continueMinutes: Int = 0): GeneratedPlaylist {
        val album = catalog.byAlbum[albumId].orEmpty().filter { it.available }
        if (album.isEmpty()) return GeneratedPlaylist(PlaylistSpec("Album-Reise"), emptyList(), 0, emptyList(), emptyMap(), listOf("Dieses Album hat keine abspielbaren Titel."))
        var ids = album.map { it.id }
        var total = album.sumOf { it.durationSec }
        val expl = mutableListOf("Album in Originalreihenfolge")
        val reasons = album.associate { it.id to listOf("from the album") }.toMutableMap()
        if (continueMinutes > 0) {
            val cont = generate(PlaylistSpec("continue", MixMode.TRACK_RADIO, seedTrackIds = ids, excludeTrackIds = ids.toSet(),
                targetDurationSec = continueMinutes * 60, familiarity = 0.5, energyCurve = EnergyCurve.STEADY))
            ids = ids + cont.trackIds
            total += cont.totalDurationSec
            reasons += cont.trackReasons
            expl += "Danach ${fmt(cont.totalDurationSec)} ähnliche Musik"
        }
        return GeneratedPlaylist(PlaylistSpec("Album-Reise"), ids, total, expl, reasons, emptyList())
    }

    // ---------------------------------------------------------------- internals

    private fun score(t: CatalogTrack, spec: PlaylistSpec, seeds: List<CatalogTrack>, seedArtists: Set<String>, bucket: String?, ctxKey: String? = contextKey(spec)): Scored {
        val reasons = mutableListOf<String>()
        val aff = taste.trackAffinity(t)
        val fam = taste.familiarity(t)
        var s = 0.0
        s += 0.35 * aff.coerceIn(-1.0, 2.0)
        reasons += taste.affinityReasons(t)
        // Familiarity target: closeness of this track's familiarity to the requested level.
        s += 0.4 * (1 - abs(spec.familiarity - fam))
        if (spec.familiarity < 0.35 && fam < 0.2) reasons += "kaum gehört"
        val artAff = t.artistIds.maxOfOrNull { taste.artistAffinity(it) } ?: 0.0
        s += 0.3 * artAff
        if (artAff > 0.5 && seedArtists.isEmpty()) reasons += "von einem Lieblingskünstler"
        var tier = 2
        if (seeds.isNotEmpty()) {
            val best = seeds.map { similarity(it, t) }.maxBy { it.score }
            s += 1.2 * best.score
            reasons += best.reasons.take(2)
        }
        if (seedArtists.isNotEmpty()) {
            if (t.artistIds.any { it in seedArtists }) { s += 0.6; tier = 0 }
            else if (t.artistIds.any { a -> seedArtists.any { a in catalog.collaborators[it].orEmpty() } }) { s += 0.35; tier = 1; reasons += "arbeitet mit ${seedArtists.joinToString { artistName(it) }}" }
        }
        if (bucket != null) s += 0.2 * (spec.genreWeights[bucket] ?: 0.0) / (spec.genreWeights.values.maxOrNull() ?: 1.0)
        t.artistIds.mapNotNull { spec.artistBoosts[it] }.maxOrNull()?.let { s *= it }
        t.genres.mapNotNull { spec.genreBoosts[it] }.maxOrNull()?.let { s *= it }
        if (taste.playedWithin(t.id, day)) s -= 0.3
        // Learned from your ratings: this song, and how this artist fits this theme.
        when (taste.feedbackFor(t.id, ctxKey)) {
            1 -> { s += 0.7; reasons += "von dir als passend markiert" }
        }
        val artistFb = t.primaryArtistIds.sumOf { taste.artistFeedbackIn(it, ctxKey) }
        if (artistFb < 0) s -= 0.4 * minOf(3, -artistFb) else if (artistFb > 0) s += 0.15 * minOf(3, artistFb)
        if (spec.useDaypart) {
            val d = taste.daypartAffinity(t)
            s += 0.5 * d
            if (d > 0.35) reasons += "hörst du oft am ${taste.nowDaypart.label}"
        }
        if (spec.preferGenres.isNotEmpty() && catalog.effectiveGenres(t).first.keys.any { g -> spec.preferGenres.any { p -> p == g || GenreVocabulary.matches(p, g) } }) {
            s += 0.45
            reasons += "passt zur Stimmung"
        }
        if (spec.preferPopular) {
            val plays = (t.serverPlayCount ?: 0) + taste.statsOf(t.id).plays * 2
            val pop = if (catalog.maxServerPlays > 0 || plays > 0) kotlin.math.ln(1.0 + plays) / kotlin.math.ln(2.0 + maxOf(catalog.maxServerPlays, plays)) else 0.0
            s += 0.7 * pop + if (t.favorite) 0.25 else 0.0
            if (pop > 0.6) reasons += "oft gehört"
        }
        if (spec.preferNeglected) {
            val st = taste.statsOf(t.id)
            if (st.historicPlays >= 3 && (taste.daysSincePlayed(t.id) ?: 0.0) > 60) { s += 0.5; reasons += "früher ${st.historicPlays}× gehört, seit ${taste.daysSincePlayed(t.id)!!.roundToInt()} Tagen nicht mehr" }
        }
        val proxy = energyProxy(t)
        when (spec.energyPreference) {
            EnergyPreference.HIGH -> s += if (proxy != null) 0.8 * proxy else -0.2
            EnergyPreference.LOW -> s += if (proxy != null) 0.8 * (1 - proxy) else -0.7 // unknown calm counts against it
            EnergyPreference.NONE -> {}
        }
        if (spec.mode == MixMode.REDISCOVER) reasons += taste.daysSincePlayed(t.id)?.let { "seit ${it.roundToInt()} Tagen nicht gehört" } ?: "lange nicht gehört"
        if (spec.mode == MixMode.FORGOTTEN_GEMS) reasons += gemEvidence(t)
        return Scored(t, s, reasons.filter { it.isNotBlank() }.distinct(), bucket, tier)
    }

    private fun energyProxy(t: CatalogTrack): Double? = catalog.energy(t)?.value

    private fun order(chosen: List<Scored>, spec: PlaylistSpec, warnings: MutableList<String>): List<CatalogTrack> {
        val pinnedFirst = chosen.filter { it.score == 99.0 }
        val rest = chosen - pinnedFirst.toSet()
        val wantsShape = spec.energyCurve != EnergyCurve.NONE || spec.mode == MixMode.FLOW
        val arranged: List<CatalogTrack> = when {
            wantsShape -> {
                val coverage = rest.count { energyProxy(it.t) != null }.toDouble() / max(1, rest.size)
                if (coverage >= 0.6) {
                    val median = rest.mapNotNull { energyProxy(it.t) }.sorted().let { it[it.size / 2] }
                    val key = { c: Scored -> energyProxy(c.t) ?: median }
                    when (spec.energyCurve) {
                        EnergyCurve.ASCENDING -> rest.sortedBy(key).map { it.t }
                        EnergyCurve.DESCENDING -> rest.sortedByDescending(key).map { it.t }
                        else -> nearestNeighbour(rest.map { it.t }) { a, b -> abs((energyProxy(a) ?: median) - (energyProxy(b) ?: median)) }
                    }
                } else {
                    warnings += "Für die meisten dieser Titel fehlen Tempo-/Energiedaten – die Reihenfolge folgt deshalb Genre und Ära statt gemessener Energie."
                    nearestNeighbour(rest.map { it.t }) { a, b -> 1 - similarity(a, b).score }
                }
            }
            spec.mode == MixMode.ARTIST_RADIO -> graduallyWiden(rest)
            else -> rest.map { it.t }
        }
        return pinnedFirst.map { it.t } + arranged
    }

    private fun graduallyWiden(items: List<Scored>): List<CatalogTrack> {
        val tiers = (0..2).map { tier -> ArrayDeque(items.filter { it.tier == tier }.sortedByDescending { it.score }) }
        val out = mutableListOf<CatalogTrack>()
        val n = items.size
        for (i in 0 until n) {
            val p = i.toDouble() / max(1, n - 1)
            val weights = doubleArrayOf(1 - p, 0.5, p)
            val tier = (0..2).filter { tiers[it].isNotEmpty() }.maxByOrNull { weights[it] } ?: break
            out += tiers[tier].removeFirst().t
        }
        return out
    }

    private fun nearestNeighbour(items: List<CatalogTrack>, dist: (CatalogTrack, CatalogTrack) -> Double): List<CatalogTrack> {
        if (items.size <= 2) return items
        val left = items.toMutableList()
        val out = mutableListOf(left.removeAt(0))
        while (left.isNotEmpty()) {
            val next = left.minBy { dist(out.last(), it) }
            left.remove(next); out += next
        }
        return out
    }

    private fun isRediscoverable(t: CatalogTrack): Boolean {
        val s = taste.statsOf(t.id)
        val days = taste.daysSincePlayed(t.id) ?: return false
        return s.historicPlays >= 3 && s.recentPlays == 0 && days > 60 && s.skips <= s.completions
    }

    private fun gemEvidence(t: CatalogTrack): List<String> = buildList {
        if (t.favorite) add("von dir favorisiert")
        if ((t.rating ?: 0) >= 4) add("mit ${t.rating}★ bewertet")
        val a = t.artistIds.maxOfOrNull { taste.artistAffinity(it) } ?: 0.0
        if (a >= 0.3) add("von einem Künstler, den du oft hörst")
        if (t.albumId != null && catalog.byAlbum[t.albumId].orEmpty().any { it.id != t.id && taste.trackAffinity(it) > 0.8 }) add("auf einem Album, das du liebst")
        if (t.artistIds.any { x -> catalog.collaborators[x].orEmpty().any { taste.artistAffinity(it) >= 0.5 } }) add("arbeitet mit einem Lieblingskünstler")
    }

    /** Rarely or long-unplayed, AND with at least one positive signal. Never-played alone is not enough. */
    private fun isForgottenGem(t: CatalogTrack): Boolean {
        val s = taste.statsOf(t.id)
        val neglected = s.plays <= 2 || (taste.daysSincePlayed(t.id) ?: Double.MAX_VALUE) > 180
        return neglected && s.skips < 2 && gemEvidence(t).isNotEmpty()
    }

    private fun isDeepCut(t: CatalogTrack): Boolean {
        val loved = t.primaryArtistIds.filter { taste.artistAffinity(it) >= 0.3 }
        if (loved.isEmpty()) return false
        return loved.any { a ->
            val plays = catalog.byArtist[a].orEmpty().map { taste.statsOf(it.id).plays + (it.serverPlayCount ?: 0) }.sorted()
            val median = plays[plays.size / 2]
            val mine = taste.statsOf(t.id).plays + (t.serverPlayCount ?: 0)
            mine < median || (median == 0 && mine == 0)
        }
    }

    private fun describe(spec: PlaylistSpec, result: List<CatalogTrack>, undated: Int, recent: Int, inferred: Int, buckets: Map<String, String?>): List<String> = buildList {
        when (spec.mode) {
            MixMode.REDISCOVER -> add("Titel, die du früher mindestens 3× gehört hast, aber nicht in den letzten 60 Tagen")
            MixMode.FORGOTTEN_GEMS -> add("Selten oder lange nicht gehörte Titel mit einem guten Grund (Favorit, Bewertung, Lieblingskünstler/-album oder Kollaboration)")
            MixMode.DEEP_CUTS -> add("Weniger gehörte Titel von Künstlern, die du oft hörst")
            MixMode.COLLABORATIONS -> add("Titel, auf denen ${spec.seedArtistIds.joinToString { artistName(it) }} mit anderen Künstlern zu hören ist")
            MixMode.ARTIST_RADIO -> add("Beginnt mit ${spec.seedArtistIds.joinToString { artistName(it) }} und nimmt nach und nach Kollaborationen und ähnliche Künstler dazu")
            MixMode.TRACK_RADIO -> add("Ähnlich zu ${spec.seedTrackIds.size} Ausgangstitel(n) – nach Künstler, Kollaborationen, Genre, Ära und Tempo (wo bekannt)")
            MixMode.REMIXES -> add("Remixe und Versionen desselben Titels")
            else -> {}
        }
        if (spec.artistIds.isNotEmpty()) add("Künstler: ${spec.artistIds.joinToString { artistName(it) }} (inkl. Gastauftritte)")
        val weights = spec.genreWeights.filterValues { it > 0 && it.isFinite() }
        val wSum = weights.values.sum()
        if (weights.isNotEmpty()) add("Genres: " + weights.entries.joinToString { (g, w) -> if (spec.genreQuotas && wSum > 0) "$g ${(100 * w / wSum).roundToInt()}%" else g } +
            if (inferred > 0) " ($inferred Titel ohne Genre-Tag über das übliche Genre ihres Künstlers erkannt)" else "")
        spec.yearRange?.let { add("Erschienen ${it.first}–${it.last}" + if (undated > 0) " ($undated Titel ohne Jahr ausgelassen)" else "") }
        spec.targetDurationSec?.let { add("Ziel-Länge ${fmt(it)}, erreicht ${fmt(result.sumOf { t -> t.durationSec })}") }
        spec.excludePlayedWithinMs?.let { add("Ohne Musik aus den letzten ${(it / 3_600_000.0).roundToInt()} h" + if (recent > 0) " ($recent Titel)" else "") }
        if (spec.excludeArtistIds.isNotEmpty()) add("Ausgeschlossen: ${spec.excludeArtistIds.joinToString { artistName(it) }}")
        if (spec.excludeSeedArtists) add("Andere Künstler als die Vorlage")
        if (spec.keywords.isNotEmpty()) add("Stichworte in Titel, Album oder Genre: ${spec.keywords.joinToString()}")
        if (spec.preferPopular) add("Bevorzugt, was in deiner Bibliothek beliebt ist")
        spec.language?.let { add("Sprache: ${LanguageGuess.label(it)} (geschätzt aus Titeln, Genres und Künstlern)") }
        if (spec.excludeGenres.isNotEmpty()) add("Ohne: ${spec.excludeGenres.joinToString()}")
        if (spec.preferGenres.isNotEmpty()) add("Bevorzugt: ${spec.preferGenres.joinToString()}")
        if (spec.countries.isNotEmpty()) add("Herkunft: ${spec.countries.joinToString { COUNTRY_NAMES[it] ?: it }}")
        if (spec.excludeLanguages.isNotEmpty()) add("Ohne ${spec.excludeLanguages.joinToString { LanguageGuess.label(it) }}e Titel")
        val boosted = spec.artistBoosts.filterValues { it > 1.0 }.keys
        if (boosted.isNotEmpty()) add("Bevorzugt: ${boosted.joinToString { artistName(it) }}")
        if (spec.pinnedTrackIds.isNotEmpty()) add("${spec.pinnedTrackIds.size} angepinnte(r) Titel behalten")
        when {
            spec.familiarity >= 0.7 -> add("Eher Musik, die du gut kennst")
            spec.familiarity <= 0.3 -> add("Eher Musik, die du selten gehört hast")
            else -> add("Mischung aus Vertrautem und selten Gehörtem")
        }
        if (spec.energyPreference != EnergyPreference.NONE) add("Bevorzugt " + (if (spec.energyPreference == EnergyPreference.HIGH) "energiegeladene" else "ruhige") + " Titel, wo Tempo-/Energiedaten vorhanden sind")
        when (spec.energyCurve) {
            EnergyCurve.ASCENDING -> add("Steigert sich in der Energie")
            EnergyCurve.DESCENDING -> add("Wird zum Ende hin ruhiger")
            EnergyCurve.STEADY -> add("Ohne abrupte Wechsel geordnet")
            EnergyCurve.NONE -> {}
        }
    }

    private fun suggestionsForEmpty(spec: PlaylistSpec, undated: Int, recent: Int): String = buildString {
        if (undated > 0) append(" $undated Titel haben kein Erscheinungsjahr.")
        if (recent > 0) append(" $recent wurden als kürzlich gehört ausgelassen.")
        if (spec.genreWeights.isNotEmpty()) append(" Versuch ein breiteres Genre.")
    }

    companion object {
        /** A mood mix should have at least this many songs before its energy limit is widened. */
        const val MIN_MOOD_TRACKS = 8
        val COUNTRY_NAMES = mapOf("CH" to "Schweiz", "AT" to "Österreich", "DE" to "Deutschland", "US" to "USA", "GB" to "Grossbritannien",
            "SE" to "Schweden", "IE" to "Irland", "CA" to "Kanada", "AU" to "Australien", "NO" to "Norwegen", "IT" to "Italien", "FR" to "Frankreich")
        fun fmt(sec: Int): String = if (sec >= 3600) "%d h %02d min".format(sec / 3600, (sec % 3600) / 60) else "${(sec / 60.0).roundToInt()} min"

        /** "60 Min. · Fokus" and "Fokus" are the same theme: ratings are stored and found under this key. */
        fun contextKey(spec: PlaylistSpec): String? = contextKey(spec.context ?: spec.title)
        fun contextKey(title: String?): String? =
            title?.replace(Regex("^\\d+\\s*Min\\.?\\s*·\\s*"), "")?.let { app.mymusic.core.text.TextNormalizer.matchKey(it) }?.takeIf { it.isNotEmpty() }
    }
}
