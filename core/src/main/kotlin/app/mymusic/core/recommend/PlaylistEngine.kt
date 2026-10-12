package app.mymusic.core.recommend

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
        if (shared.isNotEmpty()) { s += 0.35; r += "also by ${shared.joinToString { artistName(it) }}" }
        else {
            val collab = a.artistIds.firstOrNull { x -> catalog.collaborators[x].orEmpty().any { it in b.artistIds } }
            if (collab != null) { s += 0.2; r += "${artistName(collab)} has worked with ${b.artistIds.filter { it in catalog.collaborators[collab].orEmpty() }.joinToString { artistName(it) }}" }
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
                if (j >= 0.3) r += "shared genre ${(ga.keys intersect gb.keys).firstOrNull() ?: ""}".trim() + if (aInferred || bInferred) " (inferred from artist)" else ""
            }
        }
        if (a.year != null && b.year != null) {
            val p = max(0.0, 1 - abs(a.year - b.year) / 10.0)
            s += 0.1 * p
            if (abs(a.year - b.year) <= 3) r += "same era (${b.year})"
        }
        if (a.bpm != null && b.bpm != null) {
            val d = minOf(abs(a.bpm - b.bpm).toDouble(), abs(a.bpm - b.bpm * 2.0), abs(a.bpm * 2.0 - b.bpm))
            val p = max(0.0, 1 - d / 20.0)
            s += 0.1 * p
            if (d <= 6) r += "similar tempo (${b.bpm} BPM)"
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
            if (collabCount > 0) { s += 0.5 + 0.1 * min(collabCount, 5); reasons += "$collabCount shared track${if (collabCount > 1) "s" else ""}" }
            val theirs = catalog.artistGenres[other].orEmpty()
            if (mine.isNotEmpty() && theirs.isNotEmpty()) {
                val overlap = (mine.keys intersect theirs.keys).sumOf { min(mine[it]!!, theirs[it]!!) }
                if (overlap >= 0.3) { s += 0.4 * overlap; reasons += "similar genres (${(mine.keys intersect theirs.keys).take(2).joinToString()})" }
            }
            if (s <= 0.15) null else {
                val aff = taste.artistAffinity(other)
                if (aff > 0.3) reasons += "you listen to them often"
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
                    cur.second += "related to ${artistName(f)}: ${ra.reasons.firstOrNull() ?: ""}"
                    scores[ra.artistId] = (cur.first + ra.score) to cur.second
                }
            }
        }
        return scores.entries.sortedByDescending { it.value.first }.take(limit).map { RelatedArtist(it.key, it.value.first, it.value.second.toList()) }
    }

    // ---------------------------------------------------------------- generation

    private class Scored(val t: CatalogTrack, val score: Double, val reasons: List<String>, val bucket: String?, val tier: Int)

    fun generate(spec: PlaylistSpec): GeneratedPlaylist {
        val warnings = mutableListOf<String>()
        val explain = mutableListOf<String>()
        val now = taste.nowMs
        val seeds = spec.seedTrackIds.mapNotNull { catalog.byId[it] }
        val seedArtistIds = (spec.seedArtistIds + seeds.flatMap { it.primaryArtistIds }).toSet()
        val requestedGenres = spec.genreWeights.filterValues { it > 0 }.keys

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
            warnings += "Nothing in your library matches these criteria." + suggestionsForEmpty(spec, undatedSkipped, recentSkipped)
            return GeneratedPlaylist(spec, emptyList(), 0, describe(spec, emptyList(), undatedSkipped, recentSkipped, inferredGenreUsed, genreBucket), emptyMap(), warnings)
        }

        // ---- Scoring
        val scored = pool.map { score(it, spec, seeds, seedArtistIds, genreBucket[it.id]) }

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
            chosen += Scored(p, 99.0, listOf("pinned by you"), genreBucket[p.id], 0)
            total += p.durationSec
            p.primaryArtistIds.forEach { artistCount.merge(it, 1, Int::plus) }
            remaining.removeAll { it.t.id == p.id }
        }
        val quotas = if (spec.genreQuotas && requestedGenres.isNotEmpty()) {
            val sum = spec.genreWeights.values.sum()
            spec.genreWeights.mapValues { it.value / sum }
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
            if (abs(diff) > (tol ?: 90)) warnings += "Only ${fmt(total)} of matching music was available (asked for ${fmt(spec.targetDurationSec)})."
        } else if (ordered.size < min(spec.maxTracks, 10)) {
            warnings += "Only ${ordered.size} tracks matched; loosen a filter for a longer mix."
        }
        if (quotas.isNotEmpty()) {
            val achieved = quotas.keys.joinToString { g -> "$g ${(100.0 * ordered.filter { genreBucket[it.id] == g }.sumOf { it.durationSec } / max(1, total)).roundToInt()}%" }
            explain += "Genre mix achieved: $achieved"
        }
        explain.addAll(0, describe(spec, ordered, undatedSkipped, recentSkipped, inferredGenreUsed, genreBucket))
        val reasons = chosen.associate { it.t.id to it.reasons }
        return GeneratedPlaylist(spec, ordered.map { it.id }, total, explain, reasons, warnings)
    }

    /** Album in its intended order, optionally continuing into similar music. */
    fun albumJourney(albumId: String, continueMinutes: Int = 0): GeneratedPlaylist {
        val album = catalog.byAlbum[albumId].orEmpty().filter { it.available }
        if (album.isEmpty()) return GeneratedPlaylist(PlaylistSpec("Album journey"), emptyList(), 0, emptyList(), emptyMap(), listOf("This album has no playable tracks."))
        var ids = album.map { it.id }
        var total = album.sumOf { it.durationSec }
        val expl = mutableListOf("Album played in disc/track order")
        val reasons = album.associate { it.id to listOf("from the album") }.toMutableMap()
        if (continueMinutes > 0) {
            val cont = generate(PlaylistSpec("continue", MixMode.TRACK_RADIO, seedTrackIds = ids, excludeTrackIds = ids.toSet(),
                targetDurationSec = continueMinutes * 60, familiarity = 0.5, energyCurve = EnergyCurve.STEADY))
            ids = ids + cont.trackIds
            total += cont.totalDurationSec
            reasons += cont.trackReasons
            expl += "Then ${fmt(cont.totalDurationSec)} of music similar to the album"
        }
        return GeneratedPlaylist(PlaylistSpec("Album journey"), ids, total, expl, reasons, emptyList())
    }

    // ---------------------------------------------------------------- internals

    private fun score(t: CatalogTrack, spec: PlaylistSpec, seeds: List<CatalogTrack>, seedArtists: Set<String>, bucket: String?): Scored {
        val reasons = mutableListOf<String>()
        val aff = taste.trackAffinity(t)
        val fam = taste.familiarity(t)
        var s = 0.0
        s += 0.35 * aff.coerceIn(-1.0, 2.0)
        reasons += taste.affinityReasons(t)
        // Familiarity target: closeness of this track's familiarity to the requested level.
        s += 0.4 * (1 - abs(spec.familiarity - fam))
        if (spec.familiarity < 0.35 && fam < 0.2) reasons += "barely played"
        val artAff = t.artistIds.maxOfOrNull { taste.artistAffinity(it) } ?: 0.0
        s += 0.3 * artAff
        if (artAff > 0.5 && seedArtists.isEmpty()) reasons += "by an artist you love"
        var tier = 2
        if (seeds.isNotEmpty()) {
            val best = seeds.map { similarity(it, t) }.maxBy { it.score }
            s += 1.2 * best.score
            reasons += best.reasons.take(2)
        }
        if (seedArtists.isNotEmpty()) {
            if (t.artistIds.any { it in seedArtists }) { s += 0.6; tier = 0 }
            else if (t.artistIds.any { a -> seedArtists.any { a in catalog.collaborators[it].orEmpty() } }) { s += 0.35; tier = 1; reasons += "collaborator of ${seedArtists.joinToString { artistName(it) }}" }
        }
        if (bucket != null) s += 0.2 * (spec.genreWeights[bucket] ?: 0.0) / (spec.genreWeights.values.maxOrNull() ?: 1.0)
        t.artistIds.mapNotNull { spec.artistBoosts[it] }.maxOrNull()?.let { s *= it }
        t.genres.mapNotNull { spec.genreBoosts[it] }.maxOrNull()?.let { s *= it }
        if (taste.playedWithin(t.id, day)) s -= 0.3
        if (spec.preferNeglected) {
            val st = taste.statsOf(t.id)
            if (st.historicPlays >= 3 && (taste.daysSincePlayed(t.id) ?: 0.0) > 60) { s += 0.5; reasons += "you played it ${st.historicPlays}× but not for ${taste.daysSincePlayed(t.id)!!.roundToInt()} days" }
        }
        val proxy = energyProxy(t)
        when (spec.energyPreference) {
            EnergyPreference.HIGH -> if (proxy != null) s += 0.3 * proxy
            EnergyPreference.LOW -> if (proxy != null) s += 0.3 * (1 - proxy)
            EnergyPreference.NONE -> {}
        }
        if (spec.mode == MixMode.REDISCOVER) reasons += "not played in ${taste.daysSincePlayed(t.id)?.roundToInt() ?: "a long time"} days"
        if (spec.mode == MixMode.FORGOTTEN_GEMS) reasons += gemEvidence(t)
        return Scored(t, s, reasons.filter { it.isNotBlank() }.distinct(), bucket, tier)
    }

    private fun energyProxy(t: CatalogTrack): Double? = t.energy ?: t.bpm?.let { ((it - 70) / 110.0).coerceIn(0.0, 1.0) }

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
                    warnings += "Tempo/energy data is missing for most of these tracks, so the order follows genre and era continuity instead of measured energy."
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
        if (t.favorite) add("you favourited it")
        if ((t.rating ?: 0) >= 4) add("rated ${t.rating}★")
        val a = t.artistIds.maxOfOrNull { taste.artistAffinity(it) } ?: 0.0
        if (a >= 0.3) add("by an artist you play a lot")
        if (t.albumId != null && catalog.byAlbum[t.albumId].orEmpty().any { it.id != t.id && taste.trackAffinity(it) > 0.8 }) add("on an album you love")
        if (t.artistIds.any { x -> catalog.collaborators[x].orEmpty().any { taste.artistAffinity(it) >= 0.5 } }) add("collaborates with a favourite artist")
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
            MixMode.REDISCOVER -> add("Tracks you played at least 3 times in the past but not in the last 60 days")
            MixMode.FORGOTTEN_GEMS -> add("Rarely or long-unplayed tracks with a positive signal (favourite, rating, loved artist/album or collaborator)")
            MixMode.DEEP_CUTS -> add("Less-played tracks from artists you play often")
            MixMode.COLLABORATIONS -> add("Tracks where ${spec.seedArtistIds.joinToString { artistName(it) }} appears with other artists")
            MixMode.ARTIST_RADIO -> add("Starts with ${spec.seedArtistIds.joinToString { artistName(it) }}, gradually adding collaborators and similar artists")
            MixMode.TRACK_RADIO -> add("Similar to ${spec.seedTrackIds.size} seed track(s) by artist, collaborations, genre, era and tempo where known")
            MixMode.REMIXES -> add("Remixes and versions of the same song")
            else -> {}
        }
        if (spec.artistIds.isNotEmpty()) add("Artists: ${spec.artistIds.joinToString { artistName(it) }} (featured appearances included)")
        if (spec.genreWeights.isNotEmpty()) add("Genres: " + spec.genreWeights.entries.joinToString { (g, w) -> if (spec.genreQuotas) "$g ${(100 * w / spec.genreWeights.values.sum()).roundToInt()}%" else g } +
            if (inferred > 0) " ($inferred untagged tracks matched via their artist's usual genres)" else "")
        spec.yearRange?.let { add("Released ${it.first}–${it.last}" + if (undated > 0) " ($undated tracks without a year were left out)" else "") }
        spec.targetDurationSec?.let { add("Target length ${fmt(it)}, got ${fmt(result.sumOf { t -> t.durationSec })}") }
        spec.excludePlayedWithinMs?.let { add("Skipped music played in the last ${(it / 3_600_000.0).roundToInt()} h" + if (recent > 0) " ($recent tracks)" else "") }
        if (spec.excludeArtistIds.isNotEmpty()) add("Excluded: ${spec.excludeArtistIds.joinToString { artistName(it) }}")
        if (spec.excludeSeedArtists) add("Different artists from the seed")
        if (spec.pinnedTrackIds.isNotEmpty()) add("${spec.pinnedTrackIds.size} pinned track(s) kept")
        when {
            spec.familiarity >= 0.7 -> add("Leaning towards music you know well")
            spec.familiarity <= 0.3 -> add("Leaning towards music you have rarely played")
            else -> add("Balance of familiar music and rarely played tracks")
        }
        if (spec.energyPreference != EnergyPreference.NONE) add("Prefers ${spec.energyPreference.name.lowercase()}-energy tracks where tempo/energy data exists")
        when (spec.energyCurve) {
            EnergyCurve.ASCENDING -> add("Ordered to build up in energy")
            EnergyCurve.DESCENDING -> add("Ordered to wind down")
            EnergyCurve.STEADY -> add("Ordered to avoid abrupt changes")
            EnergyCurve.NONE -> {}
        }
    }

    private fun suggestionsForEmpty(spec: PlaylistSpec, undated: Int, recent: Int): String = buildString {
        if (undated > 0) append(" $undated tracks have no release year.")
        if (recent > 0) append(" $recent were excluded as recently played.")
        if (spec.genreWeights.isNotEmpty()) append(" Try a broader genre.")
    }

    companion object {
        fun fmt(sec: Int): String = if (sec >= 3600) "%d h %02d min".format(sec / 3600, (sec % 3600) / 60) else "${(sec / 60.0).roundToInt()} min"
    }
}
