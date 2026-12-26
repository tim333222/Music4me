package app.mymusic.core

import app.mymusic.core.classical.Classical
import app.mymusic.core.meta.AlbumKeys
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals

/** A big, messy library: split albums join, classical is found, pop never lands in classical. */
class LibraryShapeTest {
    @Test fun bigMessyLibrary() {
        val pop = listOf("Sido", "Elton John", "Simon & Garfunkel", "AC/DC", "Bryan Adams", "Andrea Berg", "Queen", "Clean Bandit", "Helene Fischer", "Coldplay",
            "Taylor Swift", "Kanye West", "Cro", "Peter Fox", "Die Ärzte", "Rammstein", "Adele", "Drake", "Rihanna", "Eminem") + (1..100).map { "Band $it" }
        val composers = listOf("Ludwig van Beethoven", "Johann Sebastian Bach", "Wolfgang Amadeus Mozart", "Frédéric Chopin", "Johannes Brahms", "Antonio Vivaldi")
        val rnd = Random(42)
        data class T(val id: String, val path: String, val title: String, val artist: String?, val album: String, val no: Int?, val len: Int, val composer: String?)
        val out = ArrayList<T>(); var n = 0
        for (i in 0 until 600) {
            val artist = pop[i % pop.size]
            val album = "Album $i" + if (i % 7 == 0) " (Deluxe Edition)" else ""
            val split = i % 12 == 0
            for (no in 1..12) {
                val credit = when (no % 5) { 0 -> "$artist feat. Gast $no"; 3 -> "$artist & Partner"; else -> artist }
                val folder = if (split && no > 6) "Importiert" else "$artist/Album $i"
                out += T("s${n++}", "$folder/$no.mp3", "Song $i-$no", credit, album, no, 150 + rnd.nextInt(200), null)
            }
        }
        for (i in 0 until 80) {
            val comp = composers[i % composers.size]
            for (m in 1..4) {
                val mov = listOf("I. Allegro con brio", "II. Andante con moto", "III. Scherzo. Allegro", "IV. Allegro")[m - 1]
                out += T("s${n++}", "Klassik/$i/$m.flac", "Symphony No. ${i % 9 + 1}, Op. ${60 + i}: $mov", if (i % 2 == 0) "Berliner Philharmoniker" else comp, "Sinfonien $i", m, 400 + rnd.nextInt(400), if (i % 3 == 0) null else comp)
            }
        }
        out += (1..1200).map { T("s${n++}", "Musik/Alles/$it.mp3", "Lied $it", pop[it % pop.size], "Diverse", null, 200, null) }
        out += (1..300).map { T("s${n++}", "Importiert/u$it.mp3", "Lose $it", pop[it % pop.size], "Unbekanntes Album", null, 210, null) }
        out += out.take(30).map { it.copy(id = "dup${it.id}", path = "Kopie/" + it.path) }
        val t0 = System.currentTimeMillis()
        val a = AlbumKeys.assign(out.map { AlbumKeys.Placed(it.id, it.path, it.title, it.album, null, it.artist, 1, it.no, it.len) })
        println("assign ms " + (System.currentTimeMillis() - t0) + " albums " + a.values.toSet().size)
        for (i in listOf(12, 24, 36)) println("Album $i ids: " + out.filter { it.album == "Album $i" }.map { a[it.id] }.toSet())
        val groups = out.groupBy { a[it.id] }
        val tc = System.currentTimeMillis()
        groups.values.forEach { g -> Classical.isClassicalAlbum(g.map { Classical.Song(it.title, it.album, it.artist, null, it.composer, emptyList()) }) }
        println("classify ms " + (System.currentTimeMillis() - tc))
        var cl = 0; var popCl = 0
        groups.values.forEach { g ->
            val c = Classical.isClassicalAlbum(g.map { Classical.Song(it.title, it.album, it.artist, null, it.composer, emptyList()) })
            if (c) { if (g.first().path.startsWith("Klassik/")) cl += g.size else { popCl += g.size; println("POP CLASSICAL: " + g.first()) } }
            else if (g.first().path.startsWith("Klassik/")) println("MISSED: " + g.first())
        }
        println("classical $cl pop-as-classical $popCl")
        for (i in listOf(12, 24, 36)) assertEquals(1, out.filter { it.album == "Album $i" }.map { a[it.id] }.toSet().size)
        assertEquals(320, cl); assertEquals(0, popCl)
    }
}
