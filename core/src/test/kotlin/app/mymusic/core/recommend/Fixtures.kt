package app.mymusic.core.recommend

import app.mymusic.core.artist.ArtistResolver
import app.mymusic.core.artist.RawTrack
import app.mymusic.core.artist.Resolution

/** A small library with deliberately imperfect tags and a believable listening history. */
object Fixtures {
    const val NOW = 1_790_000_000_000L // fixed clock: tests are deterministic
    private const val DAY = 86_400_000L

    val raw: List<RawTrack> = buildList {
        var n = 0
        fun add(title: String, artist: String, genre: String?, year: Int?, dur: Int, album: String, tn: Int, bpm: Int? = null, starred: Boolean = false, albumArtist: String? = null) {
            n++
            add(RawTrack("t$n", title, artist, albumId = album, albumTitle = album, albumArtistCredit = albumArtist ?: artist.substringBefore(" feat.").substringBefore(" &"),
                durationSec = dur, year = year, genres = listOfNotNull(genre), bpm = bpm, trackNumber = tn, discNumber = 1, starred = starred))
        }
        // Electronic: Nova Pulse (loved), Kite Runner, Low Tide
        for (i in 1..10) add("Pulse $i", "Nova Pulse", "Electronic", 2009 + i, 200 + i * 7, "np-album-${i / 6}", i, bpm = 118 + i * 2, starred = i <= 2)
        add("Ember Glow", "Nova Pulse feat. Ember Vale", "Electronic", 2014, 222, "np-album-2", 1, bpm = 124)
        add("Kite Line", "Kite Runner & Nova Pulse", "House", 2013, 240, "kr-album", 1, bpm = 126)
        for (i in 2..8) add("Kite $i", "Kite Runner", "House", 2010 + i, 210 + i * 5, "kr-album", i, bpm = 120 + i)
        for (i in 1..6) add("Tide $i", "Low Tide", "Ambient", 2015 + i % 3, 300 + i * 10, "lt-album", i, bpm = 80 + i * 3)
        add("Untagged Pulse", "Nova Pulse", null, 2016, 215, "np-album-3", 1) // missing genre and BPM
        // Pop: Ember Vale, Sunny Days
        for (i in 1..8) add("Ember $i", "Ember Vale", "Pop", 2011 + i, 190 + i * 4, "ev-album", i, starred = i == 3)
        for (i in 1..6) add("Sunny $i", "Sunny Days", "Synthpop", 2008 + i, 185 + i * 6, "sd-album", i)
        // Rock with no years (deliberately)
        for (i in 1..5) add("Orchard $i", "Iron Orchard", "Rock", null, 250, "io-album", i)
        // A genre nobody can estimate energy for (keeps the "honest unknown" path tested)
        for (i in 1..3) add("Mystery $i", "Mystery Act", "Zzz Experimental", 2015, 240, "my-album", i)
        // Versions of one song
        add("Pulse 1 (Kite Runner Remix)", "Nova Pulse", "Electronic", 2012, 260, "np-remixes", 1, bpm = 128)
        add("Pulse 1 - Low Tide Remix", "Nova Pulse", "Electronic", 2013, 280, "np-remixes", 2, bpm = 90)
        add("Pulse 1 (Live)", "Nova Pulse", "Electronic", 2014, 230, "np-live", 1, bpm = 120)
    }

    val resolution: Resolution = ArtistResolver().resolve(raw, emptyList())
    val catalog: Catalog = Catalog.from(raw, resolution)
    fun id(name: String) = resolution.artistByName(name)!!.id
    fun name(id: String) = resolution.artists[id]?.displayName ?: id
    fun track(title: String) = catalog.tracks.first { it.title == title }

    val events: List<ListeningEvent> = buildList {
        fun play(title: String, daysAgo: Double, times: Int = 1, skipped: Boolean = false) {
            val t = track(title)
            repeat(times) { k ->
                add(ListeningEvent(t.id, NOW - ((daysAgo + k * 0.1) * DAY).toLong(), if (skipped) 8_000 else t.durationSec * 1000L, t.durationSec * 1000L, skipped))
            }
        }
        // Current favourites
        for (i in 1..5) play("Pulse $i", daysAgo = 3.0 + i, times = 6)
        play("Kite Line", 4.0, 4)
        // Heavily played 4–8 months ago, not since → rediscover
        play("Kite 3", 150.0, 8); play("Kite 4", 200.0, 6); play("Ember 2", 120.0, 5)
        // Played yesterday
        play("Pulse 6", 0.6, 2); play("Kite 5", 1.2, 1)
        // Skipped a lot
        play("Sunny 1", 10.0, 6, skipped = true)
    }

    val taste = TasteProfile(catalog, events, NOW)
    val engine = PlaylistEngine(catalog, taste, ::name)
}
