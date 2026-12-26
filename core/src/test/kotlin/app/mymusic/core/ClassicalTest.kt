package app.mymusic.core

import app.mymusic.core.classical.Classical
import app.mymusic.core.classical.Epoch
import app.mymusic.core.classical.Form
import app.mymusic.core.meta.AlbumFixer
import app.mymusic.core.meta.LocalTrack
import app.mymusic.core.meta.ReleaseDetails
import app.mymusic.core.meta.ReleaseTrack
import app.mymusic.core.meta.TracklistMatcher
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClassicalTest {
    @Test fun titlesAreSplitIntoWorkAndMovement() {
        val t = Classical.parseTitle("Symphony No. 5 in C minor, Op. 67: I. Allegro con brio")
        assertEquals("Symphony No. 5 in C minor, Op. 67", t.work)
        assertEquals("I. Allegro con brio", t.movement)
        assertEquals(1, t.movementNo); assertEquals("op67", t.catalogue); assertEquals(5, t.number)
        val g = Classical.parseTitle("Goldberg-Variationen, BWV 988 - XXV. Variatio 25 a 2 Clav.")
        assertEquals("bwv988", g.catalogue); assertEquals(25, g.movementNo)
        assertEquals("k525", Classical.parseTitle("Eine kleine Nachtmusik, KV 525: II. Romanze").catalogue)
        assertNull(Classical.parseTitle("Clair de lune").movement)
    }

    @Test fun theSamePieceInAnotherLanguage() {
        val de = "Sinfonie Nr. 5 c-Moll op. 67: I. Allegro con brio"
        val en = "Symphony No. 5 in C Minor, Op. 67: I. Allegro con brio"
        assertTrue(TracklistMatcher.titleSimilarity(de, en) >= 0.9)
        assertTrue(TracklistMatcher.titleSimilarity("I. Allegro con brio", en) >= 0.8)
        assertTrue(TracklistMatcher.titleSimilarity("Sinfonie Nr. 5 op. 67: II. Andante con moto", en) <= 0.2, "other movement")
        assertTrue(TracklistMatcher.titleSimilarity("Symphony No. 7, Op. 92: I. Poco sostenuto", en) <= 0.2, "other work")
    }

    @Test fun composersAndPeriods() {
        assertEquals("Johann Sebastian Bach", Classical.composer("J. S. Bach")?.name)
        assertEquals("Johann Sebastian Bach", Classical.composer("Bach, Johann Sebastian")?.name)
        assertEquals("Pjotr Iljitsch Tschaikowsky", Classical.composer("Pyotr Ilyich Tchaikovsky")?.name)
        assertEquals("Richard Strauss", Classical.composer("Richard Strauss")?.name)
        assertEquals("Clara Schumann", Classical.composer("Clara Schumann")?.name)
        assertNull(Classical.composer("Taio Cruz"))
        assertEquals(Epoch.BAROQUE, Classical.composer("Vivaldi")!!.epoch)
        assertEquals(Epoch.CLASSICAL, Classical.composer("Mozart")!!.epoch)
        assertEquals(Epoch.ROMANTIC, Classical.composer("Chopin")!!.epoch)
        assertEquals(Epoch.CONTEMPORARY, Classical.composer("Arvo Pärt")!!.epoch)
    }

    @Test fun forms() {
        assertEquals(Form.SYMPHONY, Classical.formOf("Symphony No. 9 in D minor, Op. 125"))
        assertEquals(Form.CONCERTO, Classical.formOf("Klavierkonzert Nr. 2 c-Moll, op. 18"))
        assertEquals(Form.PIANO, Classical.formOf("Nocturne in E-flat major, Op. 9 No. 2"))
        assertEquals(Form.SACRED, Classical.formOf("Requiem in D minor, K. 626"))
        assertEquals(Form.CHAMBER, Classical.formOf("String Quartet No. 14 \"Death and the Maiden\""))
    }

    @Test fun albumsAreSortedIntoTheirWorld() {
        val s = { title: String, artist: String, composer: String?, genre: String? -> Classical.Song(title, "Album", artist, null, composer, listOfNotNull(genre)) }
        assertTrue(Classical.isClassicalAlbum(listOf(
            s("Symphony No. 5, Op. 67: I. Allegro con brio", "Berliner Philharmoniker", "Ludwig van Beethoven", null),
            s("Symphony No. 5, Op. 67: II. Andante con moto", "Berliner Philharmoniker", "Ludwig van Beethoven", null),
        )))
        assertTrue(Classical.isClassicalAlbum(listOf(s("Clair de lune", "Claude Debussy", null, "Classical"))))
        assertFalse(Classical.isClassicalAlbum(listOf(s("Dynamite", "Taio Cruz", null, "Pop"), s("Adagio", "Lara Fabian", null, "Pop"))))
        assertFalse(Classical.isClassicalAlbum(listOf(s("Bohemian Rhapsody", "Queen", "Freddie Mercury", "Rock"))))
    }

    @Test fun shufflingKeepsWorksTogether() {
        val tracks = listOf("A1", "A2", "A3", "B1", "B2", "C1")
        val out = Classical.shuffleWorks(tracks, { it.take(1) }, kotlin.random.Random(7))
        assertEquals(tracks.toSet(), out.toSet())
        listOf("A", "B").forEach { w -> val idx = out.withIndex().filter { it.value.startsWith(w) }.map { it.index }; assertEquals(idx, (idx.first()..idx.last()).toList()) }
        assertEquals(listOf("A1", "A2", "A3"), out.filter { it.startsWith("A") })
    }

    @Test fun classicalFixPutsPerformersWhereTheComposerWas() {
        val rel = ReleaseDetails("mb1", "Beethoven: Symphonien 5 & 7", "Ludwig van Beethoven; Berliner Philharmoniker, Herbert von Karajan", 1963, null, listOf(
            ReleaseTrack("r1", "Symphony No. 5 in C minor, Op. 67: I. Allegro con brio", "Ludwig van Beethoven", 447, 1, 1, "Ludwig van Beethoven", "Berliner Philharmoniker, Herbert von Karajan"),
            ReleaseTrack("r2", "Symphony No. 5 in C minor, Op. 67: II. Andante con moto", "Ludwig van Beethoven", 609, 2, 1, "Ludwig van Beethoven", "Berliner Philharmoniker, Herbert von Karajan"),
        ))
        val local = listOf(
            LocalTrack("a", "Sinfonie Nr. 5 c-Moll op. 67: I. Allegro con brio", "Ludwig van Beethoven", 446, 1, 1),
            LocalTrack("b", "Sinfonie Nr. 5 c-Moll op. 67: II. Andante con moto", "Karajan", 610, 2, 1),
        )
        val r = TracklistMatcher.match(local, rel)
        assertEquals(2, r.pairs.size)
        val fix = AlbumFixer.propose(r, "Beethoven 5", null, null, keepArtists = true)
        val a = fix.tracks.first { it.trackId == "a" }
        assertEquals("Berliner Philharmoniker, Herbert von Karajan", a.artist)
        assertEquals("Ludwig van Beethoven", a.composer)
        assertNull(fix.tracks.first { it.trackId == "b" }.artist, "your performer credit stays")
        assertNotNull(fix.tracks.first { it.trackId == "b" }.composer)
    }

    @Test fun musicBrainzNamesComposerAndPerformers() {
        val body = """{"id":"x","title":"Sinfonien 5 & 7","artist-credit":[{"name":"Ludwig van Beethoven"}],"media":[{"position":1,"tracks":[{"id":"t1","position":1,
            "title":"Symphony No. 5 in C minor, Op. 67: I. Allegro con brio","length":447000,"recording":{"id":"rec1","relations":[
              {"type":"performance","target-type":"work","work":{"title":"Symphony No. 5","relations":[{"type":"composer","artist":{"name":"Ludwig van Beethoven"}}]}},
              {"type":"conductor","artist":{"name":"Herbert von Karajan"}},{"type":"performing orchestra","artist":{"name":"Berliner Philharmoniker"}}]}}]}]}"""
        val asked = ArrayList<String>()
        val mb = app.mymusic.core.meta.MusicBrainzCatalog({ url, _ -> asked += url; app.mymusic.core.meta.HttpReply(200, body) }, app.mymusic.core.meta.Pace(0, sleep = {}), sleep = {})
        val t = mb.album("x", classical = true)!!.tracks.single()
        assertTrue(asked.single().contains("work-level-rels"))
        assertEquals("Ludwig van Beethoven", t.composer)
        assertEquals("Berliner Philharmoniker, Herbert von Karajan", t.performers)
    }

    @Test fun popWithComposerNamesStaysPop() {
        assertNull(Classical.composer("Bryan Adams", strict = true))
        assertNull(Classical.composer("Andrea Berg", strict = true))
        assertNull(Classical.composer("Sebastian Bach", strict = true))
        assertNull(Classical.composer("Adams, Bryan; Lange, Mutt"))
        assertEquals("Johann Sebastian Bach", Classical.composer("Bach")?.name, "a composer credit may be the surname")
        assertEquals("Joseph Haydn", Classical.composer("Franz Joseph Haydn", strict = true)?.name)
        val s = { title: String, artist: String, composer: String? -> Classical.Song(title, "Album", artist, null, composer, emptyList()) }
        assertFalse(Classical.isClassicalAlbum(listOf(s("Summer of '69", "Bryan Adams", "Adams, Bryan; Vallance, Jim"), s("Heaven", "Bryan Adams", "Bryan Adams"))))
        assertFalse(Classical.isClassicalAlbum(listOf(s("Du hast mich tausendmal belogen", "Andrea Berg", null), s("Symphonie", "Andrea Berg", null))))
        assertFalse(Classical.isClassicalAlbum(listOf(s("Symphony", "Clean Bandit", null), s("Rockabye", "Clean Bandit", null))))
        assertTrue(Classical.isClassicalAlbum(listOf(s("Clair de lune", "Lang Lang", null), s("Träumerei", "Lang Lang", null))))
        assertTrue(Classical.isClassicalAlbum(listOf(s("I. Allegro con brio", "Berliner Philharmoniker", null), s("II. Andante con moto", "Berliner Philharmoniker", null))))
        assertTrue(Classical.isClassicalAlbum(listOf(Classical.Song("Aria", "Bach: Goldberg-Variationen", "Glenn Gould", null, null, emptyList()))))
    }

    @Test fun realWorldClassicalRips() {
        fun album(vararg songs: Classical.Song) = Classical.judge(songs.toList())
        val s = { title: String, album: String, artist: String?, genre: String? -> Classical.Song(title, album, artist, null, null, listOfNotNull(genre)) }
        // Movements without numbers, performers nobody knows, no composer tag.
        assertTrue(album(s("Allegro con brio", "Symphonie Nr. 5", "Orchester X", null), s("Andante con moto", "Symphonie Nr. 5", "Orchester X", null)).classical)
        // Old rips: ID3v1 genre number 32 = Classical.
        assertTrue(album(s("Track A", "Album", "Somebody", "(32)"), s("Track B", "Album", "Somebody", "(32)")).classical)
        assertTrue(album(s("Track A", "Album", "Somebody", "Klassische Musik")).classical)
        // The composer as the only artist, surname only.
        assertTrue(album(s("Air", "Orchestersuiten", "Bach", null), s("Badinerie", "Orchestersuiten", "Bach", null)).classical)
        // The album names the composer.
        assertTrue(album(s("Lacrimosa", "Mozart Requiem", "Wiener Singverein", null), s("Dies irae", "Mozart Requiem", "Wiener Singverein", null)).classical)
        // Piano pieces: kind of work + key.
        assertTrue(album(s("Nocturne in E-flat major", "Nocturnes", "Pianist", null), s("Prelude in E minor", "Nocturnes", "Pianist", null)).classical)
        // "The Four Seasons, Spring: Allegro".
        assertTrue(album(s("The Four Seasons, Spring: Allegro", "Le quattro stagioni", "Ensemble", null), s("The Four Seasons, Spring: Largo", "Le quattro stagioni", "Ensemble", null)).classical)
        // Pop stays pop.
        assertFalse(album(s("Andante, Andante", "Super Trouper", "ABBA", null), s("The Winner Takes It All", "Super Trouper", "ABBA", null), s("Lay All Your Love on Me", "Super Trouper", "ABBA", null)).classical)
        assertFalse(album(s("Adagio for Strings", "In Search of Sunrise", "Tiësto", null), s("Lethal Industry", "In Search of Sunrise", "Tiësto", null)).classical)
        assertFalse(album(s("Glück", "Glück", "Helene Fischer", null), s("Atemlos", "Glück", "Helene Fischer", null)).classical)
        assertTrue(Classical.judge(listOf(s("Allegro con brio", "Symphonie Nr. 5", "Orchester X", null))).reasons.isNotEmpty())
    }
}
