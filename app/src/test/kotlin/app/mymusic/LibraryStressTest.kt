package app.mymusic

import app.mymusic.core.meta.MusicCatalog
import app.mymusic.core.meta.ReleaseCandidate
import app.mymusic.core.meta.ReleaseDetails
import app.mymusic.core.meta.ReleaseTrack
import app.mymusic.core.meta.SongHit
import app.mymusic.data.db.AlbumCheckEntity
import app.mymusic.data.db.SyncChangeEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.allFull
import app.mymusic.data.db.composerJson
import app.mymusic.data.db.withProposals
import app.mymusic.musicbrainz.CollectionFixer
import app.mymusic.world.WorldKind
import app.mymusic.sync.HubLibrary
import app.mymusic.data.sync.LibrarySync
import app.mymusic.ui.check.CheckViewModel
import app.mymusic.ui.classical.ClassicalLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

/**
 * A big, messy library on a real (Robolectric) Android database: albums split over folders, guests, classical,
 * pan-flute covers, junk folders, duplicates — and check results of wildly different sizes. Everything the app does
 * with the library before and during "Sammlung prüfen" must run through without a single exception.
 * Timings go to build/screenshots/stress-report.txt (published with the CI logs).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MyMusicApp::class)
class LibraryStressTest {
    private val myApp get() = RuntimeEnvironment.getApplication() as MyMusicApp
    private val c get() = myApp.container
    private val report = StringBuilder()
    private inline fun <T> timed(label: String, block: () -> T): T {
        val t0 = System.nanoTime()
        val r = block()
        report.appendLine("%-38s %7d ms".format(label, (System.nanoTime() - t0) / 1_000_000))
        return r
    }

    private var n = 0
    private fun track(path: String, title: String, artist: String?, album: String, no: Int?, len: Int, aa: String? = null, composer: String? = null, genre: String? = null) =
        TrackEntity(id = "s${n++}", title = title, artistCredit = artist, albumId = "tmp", albumTitle = album, albumArtistCredit = aa, artistsJson = null,
            albumArtistsJson = null, contributorsJson = composer?.let(::composerJson), genresJson = genre?.let { "[\"$it\"]" }, durationSec = len, year = 2000,
            bpm = null, trackNumber = no, discNumber = 1, musicBrainzId = null, coverArt = null, suffix = "mp3", bitRate = 320, sizeBytes = 8_000_000, path = path,
            playCount = 0, createdAtMs = 0, starred = false, userRating = null, contentHash = "h$n", syncGeneration = 0)

    private val pop = listOf("Sido", "Elton John", "Simon & Garfunkel", "AC/DC", "Bryan Adams", "Andrea Berg", "Queen", "Clean Bandit", "Helene Fischer", "Coldplay",
        "Taylor Swift", "Kanye West", "Cro", "Peter Fox", "Die Ärzte", "Rammstein", "Adele", "Drake", "Rihanna", "Eminem") + (1..100).map { "Band $it" }
    private val composers = listOf("Ludwig van Beethoven", "Johann Sebastian Bach", "Wolfgang Amadeus Mozart", "Frédéric Chopin", "Johannes Brahms", "Antonio Vivaldi")
    private val releases = ArrayList<ReleaseDetails>()

    private fun library(): List<TrackEntity> {
        val rnd = Random(42)
        val out = ArrayList<TrackEntity>()
        // 600 pop albums, some split over two folders, with guests.
        for (i in 0 until 600) {
            val artist = pop[i % pop.size]
            val album = "Album $i" + if (i % 7 == 0) " (Deluxe Edition)" else ""
            val split = i % 12 == 0
            val songs = (1..12).map { no ->
                val credit = when (no % 5) { 0 -> "$artist feat. Gast $no"; 3 -> "$artist & Partner"; else -> artist }
                val folder = if (split && no > 6) "Importiert" else "$artist/Album $i"
                track("$folder/$no.mp3", "Song $i-$no", credit, album, no, 150 + rnd.nextInt(200))
            }
            out += songs
            if (i < 40) releases += ReleaseDetails("dz:$i", "Album $i", artist, 2000, null,
                songs.map { ReleaseTrack("r${it.id}", it.title, artist, it.durationSec, it.trackNumber!!, 1) }, listOf("Pop"), barcode = null, coverUrl = null)
        }
        // A pan-flute copy of the first Elton John album in the catalogue: must never be taken.
        releases += releases.first { it.artistCredit == "Elton John" }.let { r -> r.copy(id = "dz:pan", title = "Panflute plays Elton John", artistCredit = "Panflute Masters") }
        // 80 classical albums.
        for (i in 0 until 80) {
            val comp = composers[i % composers.size]
            out += (1..4).map { m ->
                val mov = listOf("I. Allegro con brio", "II. Andante con moto", "III. Scherzo. Allegro", "IV. Allegro")[m - 1]
                track("Klassik/$i/$m.flac", "Symphony No. ${i % 9 + 1}, Op. ${60 + i}: $mov", if (i % 2 == 0) "Berliner Philharmoniker" else comp, "Sinfonien $i", m, 400 + rnd.nextInt(400),
                    composer = if (i % 3 == 0) null else comp)
            }
        }
        // Junk: one folder "album" with 1200 songs, and loose "Unbekanntes Album" songs.
        out += (1..1200).map { track("Musik/Alles/$it.mp3", "Lied $it", pop[it % pop.size], "Diverse", null, 200) }
        out += (1..300).map { track("Importiert/u$it.mp3", "Lose $it", pop[it % pop.size], "Unbekanntes Album", null, 210) }
        // Duplicates of a few songs in another folder.
        out += out.take(30).map { it.copy(id = "dup${it.id}", path = "Kopie/" + it.path) }
        return out
    }

    private class Fake(val albums: List<ReleaseDetails>) : MusicCatalog {
        override val key = "dz"
        override val fast = true
        override fun owns(id: String) = id.startsWith("dz:")
        override fun searchAlbums(artist: String?, title: String) = albums.filter { title.contains(it.title) || it.title.contains(title) }
            .map { ReleaseCandidate(it.id, it.title, it.artistCredit, trackCount = it.tracks.size) }
        override fun album(id: String) = albums.firstOrNull { it.id == id }
        override fun searchSongs(title: String, artist: String?) = albums.flatMap { a -> a.tracks.filter { it.title == title }.map { SongHit(it.title, it.artistCredit, it.lengthSec, a.id, a.title) } }
    }

    @Test fun bigMessyLibraryRunsThrough() {
        try { runBlocking { scenario() } } catch (e: Throwable) { report.appendLine("FEHLER: " + e.stackTraceToString().take(4000)); throw e }
        finally { File("build/screenshots").apply { mkdirs() }.resolve("stress-report.txt").writeText(report.toString()) }
    }

    private suspend fun scenario() {
        // In the app AndroidX Startup sets up WorkManager; Robolectric doesn't run it.
        runCatching { androidx.work.WorkManager.initialize(myApp, androidx.work.Configuration.Builder().setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor()).build()) }
        val db = c.db
        val tracks = library()
        timed("Songs speichern (${tracks.size})") { tracks.chunked(500).forEach { db.library().upsertTracks(it) } }
        timed("Alben bauen + zusammenführen") { HubLibrary(c).rebuildAlbums() }
        timed("Künstler auflösen") { LibrarySync(db, null).resolveArtists() }
        timed("Klassik einordnen") { c.world.refresh() }

        val present = db.library().presentTracks()
        // Split albums are one album again.
        for (i in listOf(12, 24, 36)) {
            val split = present.filter { it.albumTitle == "Album $i" }
            assertEquals("Album $i has 12 songs", 12, split.size)
            assertEquals("Album $i in two folders is one album", 1, split.mapNotNull { it.albumId }.toSet().size)
        }
        // Classical in its world, pop never.
        val classical = present.filter { c.world.isClassical(it) }
        assertEquals("all 320 movements are classical", 320, classical.count { it.path!!.startsWith("Klassik/") })
        assertEquals("no pop album is classical", 0, classical.count { !it.path!!.startsWith("Klassik/") })
        report.appendLine("Alben: ${db.library().presentAlbums().size}, Klassik-Alben: ${c.world.classicalAlbums.value.size}")

        // Check results of wildly different sizes (a few bytes … 300 KB) — the list that crashed before.
        val albums = db.library().presentAlbums()
        val rnd = Random(7)
        timed("Prüfergebnisse schreiben (${albums.size})") {
            albums.forEachIndexed { i, a ->
                val size = if (i % 10 == 0) 100_000 + rnd.nextInt(200_000) else rnd.nextInt(3_000)
                db.checks().upsert(AlbumCheckEntity(a.id, "rel$i", a.name, a.artistCredit, 2000, 12, null, 1.5, 0, false,
                    "{\"v\":1,\"pad\":\"" + "x".repeat(size) + "\"}"))
            }
        }
        val lite = timed("Liste der Prüfergebnisse") { db.checks().all().first() }
        assertEquals("check list complete", albums.size, lite.size)
        timed("Vorschläge einzeln lesen") { db.checks().withProposals(lite) }
        timed("Alle Prüfergebnisse komplett") { db.checks().allFull() }
        // The screen itself.
        val vm = CheckViewModel(myApp)
        timed("Bildschirm „Sammlung prüfen“") {
            // The screen's data runs on the main thread: let Robolectric's main looper work while we wait.
            val sub = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch { vm.ui.collect { } }
            val until = System.currentTimeMillis() + 60_000
            while (vm.ui.value.totalAlbums == 0 && System.currentTimeMillis() < until) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(20)
            }
            sub.cancel()
            assertTrue("screen shows the albums", vm.ui.value.totalAlbums > 0)
            report.appendLine("Bildschirm: ${vm.ui.value.totalAlbums} Alben, ${vm.ui.value.checked} geprüft")
        }

        // Sync queue with changes of very different sizes.
        timed("Sync-Warteschlange (3000)") {
            (0 until 3000).forEach { i -> db.sync().put(SyncChangeEntity("albumcheck", "a$i", "y".repeat(if (i % 15 == 0) 250_000 else 50), i.toLong())) }
            var read = 0
            for (k in db.sync().pendingKeys(500)) { read += db.sync().dataOf(k.collection, k.id, k.updatedAt)?.length ?: 0 }
            assertTrue("sync data read", read > 0)
        }

        // The check engine on real data with a fixed catalogue: finds, stores, applies and undoes without errors.
        CollectionFixer.testCatalogs = listOf(Fake(releases))
        try {
            val fixer = CollectionFixer(c)
            var found = 0; var applied = 0
            timed("Erkennen + übernehmen (40 Alben)") {
                val known = releases.map { it.title }.toSet()
                for (a in db.library().presentAlbums().filter { it.name.removeSuffix(" (Deluxe Edition)") in known }.take(40)) {
                    val ts = db.library().albumTracksOnce(a.id).filter { !it.missing }
                    val out = fixer.identify(a, ts)
                    val best = out.best ?: continue
                    assertTrue("never the pan-flute copy", !best.details.title.contains("Panflute"))
                    found++
                    fixer.store(a, best, null, db.checks().get(a.id))
                    if (best.sure && fixer.apply(a.id, rebuild = false) > 0) applied++
                }
                fixer.finishBatch()
            }
            // Undo of one correction works and the album is back.
            val one = db.checks().allFull().first { CollectionFixer.decode(it.proposalJson)?.applied == true }
            timed("Rückgängig (1 Album)") { fixer.undo(one.albumId, ignore = false) }
            report.appendLine("gefunden: $found, übernommen: $applied")
            assertTrue("most of the known albums are found", found >= 30)
        } finally { CollectionFixer.testCatalogs = null }

        timed("DJ-Gehirn Musik") { c.brain.get(WorldKind.MUSIC) }
        timed("DJ-Gehirn Klassik") { c.brain.get(WorldKind.CLASSICAL) }
        timed("Klassik-Bibliothek") { ClassicalLibrary.build(classical, db.library().presentAlbums().filter { c.world.isClassical(it.id) }) }

        println(report)
    }
}
