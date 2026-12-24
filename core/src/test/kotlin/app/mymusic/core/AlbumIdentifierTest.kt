package app.mymusic.core

import app.mymusic.core.json.Json
import app.mymusic.core.meta.AlbumIdentifier
import app.mymusic.core.meta.AlbumKeys
import app.mymusic.core.meta.CatalogDown
import app.mymusic.core.meta.DeezerCatalog
import app.mymusic.core.meta.HttpGet
import app.mymusic.core.meta.HttpReply
import app.mymusic.core.meta.ItunesCatalog
import app.mymusic.core.meta.LocalTrack
import app.mymusic.core.meta.MusicBrainzCatalog
import app.mymusic.core.meta.MusicCatalog
import app.mymusic.core.meta.Pace
import app.mymusic.core.meta.ReleaseCandidate
import app.mymusic.core.meta.ReleaseDetails
import app.mymusic.core.meta.ReleaseTrack
import app.mymusic.core.meta.SongHit
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlbumIdentifierTest {
    private fun bib(id: String, extra: Int = 0, upc: String? = null): ReleaseDetails {
        val base = listOf("Hells Bells" to 312, "Shoot to Thrill" to 317, "What Do You Do for Money Honey" to 215, "Givin the Dog a Bone" to 211,
            "Let Me Put My Love Into You" to 255, "Back in Black" to 255, "You Shook Me All Night Long" to 210, "Have a Drink on Me" to 238)
        val bonus = (1..extra).map { "Bonus Live $it" to 300 + it }
        return ReleaseDetails(id, if (extra > 0) "Back in Black (Deluxe)" else "Back in Black", "AC/DC", 1980, null,
            (base + bonus).mapIndexed { i, (t, l) -> ReleaseTrack("$id-$i", t, "AC/DC", l, i + 1, 1) }, listOf("Rock"), barcode = upc)
    }

    private val mine = listOf(
        LocalTrack("a", "01 hells bells", "ACDC", 313, 1, null),
        LocalTrack("b", "Shoot To Thrill (Remastered)", "AC/DC", 317, 2, null),
        LocalTrack("c", "what do you do for money honey", "AC/DC", 214, 3, null),
        LocalTrack("d", "Track 04", "AC/DC", 211, 4, null),
        LocalTrack("e", "Let Me Put My Love Into You", "AC/DC", 256, 5, null),
        LocalTrack("f", "Back In Black", "AC/DC", 255, 6, null),
        LocalTrack("g", "You Shook Me All Night Long", "AC/DC", 210, 7, null),
        LocalTrack("h", "Have A Drink On Me", "AC/DC", 238, 8, null),
    )

    /** A catalogue from a fixed list of albums: album search by words, song search by title. */
    private class Fake(override val key: String, val albums: List<ReleaseDetails>, override val fast: Boolean = true, val failing: Boolean = false) : MusicCatalog {
        val calls = ArrayList<String>()
        override fun owns(id: String) = albums.any { it.id == id }
        override fun searchAlbums(artist: String?, title: String): List<ReleaseCandidate> {
            calls += "albums:$title"; if (failing) throw CatalogDown("weg")
            return albums.filter { a -> title.lowercase().split(" ").any { w -> w.length > 2 && a.title.lowercase().contains(w) } }
                .map { ReleaseCandidate(it.id, it.title, it.artistCredit, trackCount = it.tracks.size, year = it.year) }
        }
        override fun album(id: String): ReleaseDetails? { calls += "album:$id"; return albums.firstOrNull { it.id == id } }
        override fun searchSongs(title: String, artist: String?): List<SongHit> {
            calls += "songs:$title"; if (failing) throw CatalogDown("weg")
            val key = app.mymusic.core.text.TextNormalizer.matchKey(title.replace(Regex("^\\d+\\s*"), "").replace(Regex("\\(.*\\)"), ""))
            return albums.flatMap { a -> a.tracks.filter { app.mymusic.core.text.TextNormalizer.matchKey(it.title) == key }.map { t -> SongHit(t.title, t.artistCredit, t.lengthSec, a.id, a.title) } }
        }
        override fun byBarcode(upc: String) = albums.filter { it.barcode == upc }
    }

    @Test fun messyAlbumNameIsFoundByAlbumSearch() {
        val dz = Fake("dz", listOf(bib("dz:1")))
        val o = AlbumIdentifier.identify("Back In Black [Remastered] CD1", "ACDC", null, mine, listOf(dz))
        val best = assertNotNull(o.best)
        assertEquals("dz:1", best.details.id)
        assertTrue(best.sure, "combined ${best.combined}")
        assertEquals("album", best.via)
        assertEquals("Givin the Dog a Bone", best.fix.tracks.first { it.trackId == "d" }.title)
    }

    @Test fun unknownAlbumIsFoundThroughItsSongs() {
        val dz = Fake("dz", listOf(bib("dz:1"), ReleaseDetails("dz:9", "Highway to Hell", "AC/DC", 1979, null, listOf(ReleaseTrack("x", "Highway to Hell", "AC/DC", 208, 1, 1)))))
        val o = AlbumIdentifier.identify("Unbekanntes Album", "AC/DC", null, mine, listOf(dz))
        val best = assertNotNull(o.best)
        assertEquals("dz:1", best.details.id)
        assertEquals("songs", best.via)
        assertTrue(best.sure)
        assertTrue(best.fix.albumChanged)
        assertFalse(dz.calls.any { it.startsWith("albums:") }, "no album search for a name that says nothing")
    }

    @Test fun wrongAlbumNameIsCorrectedThroughTheSongs() {
        val dz = Fake("dz", listOf(bib("dz:1")))
        val o = AlbumIdentifier.identify("Greatest Hits", "AC/DC", null, mine, listOf(dz))
        assertEquals("Back in Black", assertNotNull(o.best).fix.album)
    }

    @Test fun theEditionThatFitsWins() {
        val dz = Fake("dz", listOf(bib("dz:deluxe", extra = 8), bib("dz:std")))
        val o = AlbumIdentifier.identify("Unbekanntes Album", "AC/DC", null, mine, listOf(dz))
        assertEquals("dz:std", assertNotNull(o.best).details.id)
    }

    @Test fun barcodeLeadsToTheMusicBrainzRelease() {
        val dz = Fake("dz", listOf(bib("dz:1", upc = "0075678326226")))
        val mb = Fake("mb", listOf(bib("mbid-1", upc = "0075678326226")), fast = false)
        val o = AlbumIdentifier.identify("Back in Black", "AC/DC", 1980, mine, listOf(dz, mb))
        assertEquals("mbid-1", assertNotNull(o.best).details.id)
        assertEquals("barcode", o.best!!.via)
    }

    @Test fun aCatalogueThatIsDownMeansLaterNotNotFound() {
        val dz = Fake("dz", emptyList(), failing = true)
        val it = Fake("it", listOf(bib("it:5")))
        val o = AlbumIdentifier.identify("Back in Black", "AC/DC", null, mine, listOf(dz, it))
        assertEquals("it:5", assertNotNull(o.best).details.id)
        assertTrue(o.incomplete)
    }

    @Test fun otherAlbumIsNeverForced() {
        val dz = Fake("dz", listOf(ReleaseDetails("dz:2", "Back in Black", "Some Cover Band", 2001, null,
            (1..8).map { ReleaseTrack("q$it", "Other Song $it", "Some Cover Band", 180, it, 1) })))
        val o = AlbumIdentifier.identify("Back in Black", "AC/DC", null, mine, listOf(dz))
        assertNull(o.best)
        assertFalse(o.incomplete)
    }

    @Test fun junkNames() {
        listOf("Unbekanntes Album", "Unknown Album", "CD1", "Singles", "Downloads", "", "2003").forEach { assertTrue(AlbumIdentifier.isJunkAlbum(it), it) }
        listOf("Back in Black", "1989", "21", "Nevermind").filter { it.any(Char::isLetter) }.forEach { assertFalse(AlbumIdentifier.isJunkAlbum(it), it) }
    }

    // ---- real answer shapes of the services (parsed by the shared catalogues)

    private class Http(val answers: Map<String, String>) : HttpGet {
        val asked = ArrayList<String>()
        override fun get(url: String, headers: Map<String, String>): HttpReply {
            asked += url
            val body = answers.entries.firstOrNull { url.contains(it.key) }?.value ?: return HttpReply(404, "")
            return HttpReply(200, body)
        }
    }
    private val noWait = Pace(0, sleep = {})

    @Test fun deezerAnswersAreRead() {
        val http = Http(mapOf(
            "search/album" to """{"data":[{"id":302127,"title":"Back In Black","nb_tracks":10,"artist":{"id":115,"name":"AC/DC"},"record_type":"album"}],"total":1}""",
            "album/302127/tracks" to """{"data":[{"id":3135553,"title":"Hells Bells (Remastered)","title_short":"Hells Bells","duration":312,"track_position":1,"disk_number":1,"artist":{"name":"AC/DC"}},
                {"id":3135554,"title":"Shoot to Thrill","title_short":"Shoot to Thrill","duration":317,"track_position":2,"disk_number":1,"artist":{"name":"AC/DC"}}],"total":2}""",
            "album/302127" to """{"id":302127,"title":"Back In Black","upc":"886443596587","release_date":"1980-07-25","cover_xl":"https://e-cdns-images.dzcdn.net/x/1000x1000.jpg",
                "genres":{"data":[{"id":152,"name":"Rock"}]},"artist":{"id":115,"name":"AC/DC"},"tracks":{"data":[]}}""",
            "search/track" to """{"data":[{"id":3135553,"title":"Hells Bells","title_short":"Hells Bells","duration":312,"artist":{"name":"AC/DC"},"album":{"id":302127,"title":"Back In Black"}}]}""",
        ))
        val dz = DeezerCatalog(http, noWait, sleep = {})
        val c = dz.searchAlbums("AC/DC feat. Someone", "Back In Black [Remastered]").single()
        assertEquals("dz:302127", c.id); assertEquals(10, c.trackCount)
        assertTrue(http.asked.first().contains("album%3A%22Back+In+Black%22"), http.asked.first()) // cleaned title, no guests
        val d = assertNotNull(dz.album("dz:302127"))
        assertEquals(listOf("Hells Bells", "Shoot to Thrill"), d.tracks.map { it.title })
        assertEquals(1980, d.year); assertEquals("886443596587", d.barcode); assertEquals(listOf("Rock"), d.genres)
        assertEquals("dz:302127", dz.searchSongs("Hells Bells", "AC/DC").single().albumId)
    }

    @Test fun appleAnswersAreRead() {
        val http = Http(mapOf(
            "entity=album" to """{"resultCount":1,"results":[{"wrapperType":"collection","collectionId":574050396,"collectionName":"Back In Black","artistName":"AC/DC","trackCount":10,"releaseDate":"1980-07-25T07:00:00Z"}]}""",
            "lookup" to """{"resultCount":3,"results":[{"wrapperType":"collection","collectionId":574050396,"collectionName":"Back In Black","artistName":"AC/DC","releaseDate":"1980-07-25T07:00:00Z","primaryGenreName":"Rock","artworkUrl100":"https://is1.mzstatic.com/a/100x100bb.jpg"},
                {"wrapperType":"track","trackId":2,"trackName":"Shoot to Thrill","artistName":"AC/DC","trackTimeMillis":317000,"trackNumber":2,"discNumber":1},
                {"wrapperType":"track","trackId":1,"trackName":"Hells Bells","artistName":"AC/DC","trackTimeMillis":312000,"trackNumber":1,"discNumber":1}]}""",
        ))
        val it = ItunesCatalog(http, noWait)
        assertEquals("it:574050396", it.searchAlbums("AC/DC", "Back In Black").single().id)
        val d = assertNotNull(it.album("it:574050396"))
        assertEquals(listOf("Hells Bells", "Shoot to Thrill"), d.tracks.map { t -> t.title })
        assertEquals("https://is1.mzstatic.com/a/1200x1200bb.jpg", d.coverUrl)
    }

    @Test fun musicBrainzAnswersAreReadAndOutagesStopAsking() {
        val http = Http(mapOf(
            "ws/2/release/?" to """{"releases":[{"id":"b0f4a2f1","score":100,"title":"Back in Black","track-count":10,"date":"1980-07-25",
                "artist-credit":[{"name":"AC/DC","artist":{"id":"66c662b6","name":"AC/DC"}}],"release-group":{"id":"rg1"}}]}""",
            "ws/2/release/b0f4a2f1" to """{"id":"b0f4a2f1","title":"Back in Black","barcode":"075678326226","artist-credit":[{"name":"AC/DC","joinphrase":""}],
                "release-group":{"id":"rg1","first-release-date":"1980-07-25","genres":[{"name":"hard rock","count":9}]},
                "media":[{"position":1,"tracks":[{"id":"t1","position":1,"title":"Hells Bells","length":312000,"recording":{"id":"rec1","title":"Hells Bells"}}]}]}""",
        ))
        val seen = ArrayList<Pair<String, String>>()
        val mb = MusicBrainzCatalog(http, noWait, sleep = {}, onArtists = { seen += it })
        assertEquals("b0f4a2f1", mb.searchAlbums("AC/DC", "Back in Black").first().id)
        assertEquals("66c662b6" to "AC/DC", seen.first())
        val d = assertNotNull(mb.album("b0f4a2f1"))
        assertEquals("rec1", d.tracks.single().recordingId); assertEquals(312, d.tracks.single().lengthSec); assertEquals(listOf("hard rock"), d.genres)

        var now = 0L
        val busy = object : HttpGet { var n = 0; override fun get(url: String, headers: Map<String, String>): HttpReply { n++; return HttpReply(503, "") } }
        val down = MusicBrainzCatalog(busy, noWait, clock = { now }, sleep = {})
        runCatching { down.searchAlbums("AC/DC", "Back in Black") }.exceptionOrNull().let { assertTrue(it is CatalogDown) }
        val after = busy.n
        runCatching { down.album("x") }
        assertEquals(after, busy.n, "left alone for ten minutes")
        now += 11 * 60_000L
        runCatching { down.album("x") }
        assertTrue(busy.n > after)
    }

    @Test fun jsonReader() {
        val o = Json.obj("""{"a":[1,2.5,"x\u00e9\n",true,null,{"b":-3e2}],"c":""}""")!!
        assertEquals(listOf(1L, 2.5, "xé\n", true, null, mapOf("b" to -300.0)), o["a"])
        assertNull(Json.obj("{broken"))
    }

    @Test fun albumKeysMatchTheAppRules() {
        val s = { id: String, path: String, album: String?, artist: String -> AlbumKeys.Song(id, path, "t", artist, album, null, null, null, null, null, null) }
        val albums = AlbumKeys.group(listOf(
            s("1", "AC-DC/Back in Black/CD 1/01.mp3", "Back in Black", "AC/DC"),
            s("2", "AC-DC/Back in Black/CD 2/01.mp3", "Back in Black", "AC/DC feat. X"),
            s("3", "Importiert/a.mp3", "Greatest Hits", "Queen"),
            s("4", "Importiert/b.mp3", "Greatest Hits", "ABBA"),
        ))
        assertEquals(3, albums.size)
        val bib = albums.first { it.name == "Back in Black" }
        assertEquals(2, bib.songs.size); assertEquals("AC/DC", bib.artist)
        assertEquals(AlbumKeys.syncId("AC/DC", "Back in Black"), bib.syncId)
        assertEquals("Simon & Garfunkel", AlbumKeys.mainArtist("Simon & Garfunkel feat. Someone"))
        assertEquals("Drake", AlbumKeys.mainArtist("Drake (feat. Rihanna)"))
    }
}
