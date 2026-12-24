package app.mymusic.core.tidy

import java.time.Instant
import java.time.ZoneId

/** One listen: which song, when, how long. */
data class Listen(val trackId: String, val atMs: Long, val listenedMs: Long, val skipped: Boolean)

/** A song's facts for the review. */
data class ReviewSong(val id: String, val title: String, val artist: String?, val album: String?, val albumId: String?, val cover: String?, val genres: List<String>)

/** Your listening in a period: like Spotify Wrapped, from your own history on this phone. */
data class ReviewResult(
    val minutes: Long,
    val plays: Int,
    val topSongs: List<Pair<ReviewSong, Int>>,
    val topArtists: List<Pair<String, Int>>,
    val topAlbums: List<Pair<ReviewSong, Int>>,
    val topGenres: List<Pair<String, Int>>,
    /** Listens per part of the day: Morgen, Mittag, Abend, Nacht. */
    val dayParts: List<Pair<String, Int>>,
    /** Songs first heard in this period and played at least twice. */
    val discoveries: List<ReviewSong>,
)

object Review {
    fun of(listens: List<Listen>, songs: Map<String, ReviewSong>, fromMs: Long, toMs: Long, zone: ZoneId = ZoneId.systemDefault()): ReviewResult {
        val firstEver = listens.groupBy { it.trackId }.mapValues { (_, l) -> l.minOf { it.atMs } }
        val inRange = listens.filter { it.atMs in fromMs until toMs && !it.skipped && it.listenedMs >= 30_000 }
        val counts = inRange.groupingBy { it.trackId }.eachCount()
        val known = counts.mapNotNull { (id, n) -> songs[id]?.let { it to n } }
        val topSongs = known.sortedByDescending { it.second }.take(10)
        val topArtists = known.groupBy { it.first.artist ?: "Unbekannt" }.mapValues { (_, l) -> l.sumOf { it.second } }.entries.sortedByDescending { it.value }.take(10).map { it.key to it.value }
        val topAlbums = known.filter { it.first.albumId != null }.groupBy { it.first.albumId }.map { (_, l) -> l.first().first to l.sumOf { it.second } }.sortedByDescending { it.second }.take(8)
        val topGenres = known.flatMap { (s, n) -> s.genres.take(2).map { it.lowercase() to n } }.groupBy { it.first }.mapValues { (_, l) -> l.sumOf { it.second } }
            .entries.sortedByDescending { it.value }.take(6).map { it.key.replaceFirstChar(Char::uppercaseChar) to it.value }
        val parts = listOf("Morgen" to 5..10, "Mittag" to 11..16, "Abend" to 17..21)
        val dayParts = inRange.groupingBy { l ->
            val h = Instant.ofEpochMilli(l.atMs).atZone(zone).hour
            parts.firstOrNull { h in it.second }?.first ?: "Nacht"
        }.eachCount().let { m -> listOf("Morgen", "Mittag", "Abend", "Nacht").map { it to (m[it] ?: 0) } }
        val discoveries = counts.filter { (id, n) -> n >= 2 && (firstEver[id] ?: 0) >= fromMs }.keys.mapNotNull(songs::get).take(12)
        return ReviewResult(inRange.sumOf { it.listenedMs } / 60_000, inRange.size, topSongs, topArtists, topAlbums, topGenres, dayParts, discoveries)
    }

    /** What you heard on this day one year ago (± nothing: exactly that calendar day). */
    fun yearAgo(listens: List<Listen>, songs: Map<String, ReviewSong>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<ReviewSong> {
        val day = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().minusYears(1)
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli(); val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return listens.filter { it.atMs in from until to && !it.skipped }.map { it.trackId }.distinct().mapNotNull(songs::get)
    }
}
