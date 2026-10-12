package app.mymusic.core.catalog

import app.mymusic.core.artist.CreditRole
import app.mymusic.core.artist.RawTrack
import app.mymusic.core.artist.Resolution

/**
 * Tracks are identified by their server ID and are NEVER merged. Different editions (live, remaster
 * years, remixes, radio edits) always remain separate. This only *suggests* likely duplicate files:
 * same base title, same primary artists, same edition signature and near-identical duration.
 */
object DuplicateDetector {
    data class PossibleDuplicate(val trackIds: List<String>, val reason: String)

    fun find(tracks: List<RawTrack>, resolution: Resolution, durationToleranceSec: Int = 2): List<PossibleDuplicate> {
        val groups = tracks.groupBy { t ->
            val ti = resolution.titles[t.serverId] ?: TitleParser.parse(t.title)
            Triple(ti.baseKey, resolution.artistIdsForTrack(t.serverId, CreditRole.PRIMARY).sorted(), ti.editionSignature)
        }
        val out = mutableListOf<PossibleDuplicate>()
        for ((_, g) in groups) {
            if (g.size < 2) continue
            val sorted = g.sortedBy { it.durationSec ?: Int.MAX_VALUE }
            var cluster = mutableListOf(sorted.first())
            fun flush() { if (cluster.size > 1) out += PossibleDuplicate(cluster.map { it.serverId }, "Same title, artists and version; durations within ${durationToleranceSec}s") }
            for (t in sorted.drop(1)) {
                val prev = cluster.last()
                val close = t.durationSec != null && prev.durationSec != null && t.durationSec - prev.durationSec <= durationToleranceSec
                if (close) cluster += t else { flush(); cluster = mutableListOf(t) }
            }
            flush()
        }
        return out
    }
}
