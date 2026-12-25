package app.mymusic

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.design.LargeTitle
import app.mymusic.ui.library.ActionRow
import app.mymusic.ui.library.Hero
import app.mymusic.ui.library.LibraryCounts
import app.mymusic.ui.library.LibraryOverview
import app.mymusic.ui.library.TrackRow
import app.mymusic.ui.settings.SettingsOverview
import app.mymusic.ui.theme.MyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws the main screens as pictures (build/screenshots), in the Titan 2 Elite's size (411 × 457 dp) and a tall
 * phone's, so the design can be checked without a device. Published with the CI logs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            MyMusicTheme(mode = "dark") { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
        }
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val albums = listOf(
        album("a1", "Goldberg-Variationen", "Johann Sebastian Bach", 1981), album("a2", "Gold", "ABBA", 1992),
        album("a3", "Nocturnes", "Frédéric Chopin", 1965), album("a4", "Divide", "Ed Sheeran", 2017),
    )
    private fun album(id: String, name: String, artist: String, year: Int) = AlbumEntity(id, name, artist, year, null, 12, 3000, 0, 0)
    private fun track(n: Int, title: String, artist: String, album: String) = TrackEntity(
        id = "t$n", title = title, artistCredit = artist, albumId = "a1", albumTitle = album, albumArtistCredit = null, artistsJson = null,
        albumArtistsJson = null, contributorsJson = null, genresJson = null, durationSec = 180 + n * 13, year = 1981, bpm = null, trackNumber = n,
        discNumber = 1, musicBrainzId = null, coverArt = null, suffix = "flac", bitRate = null, sizeBytes = null, path = null, playCount = null,
        createdAtMs = 0, starred = false, userRating = null, contentHash = "", syncGeneration = 0, missing = false,
    )
    private val goldberg = listOf(
        track(1, "Goldberg-Variationen, BWV 988: Aria", "Glenn Gould", "Goldberg-Variationen"),
        track(2, "Variatio 1 a 1 Clav.", "Glenn Gould", "Goldberg-Variationen"),
        track(3, "Variatio 2 a 1 Clav.", "Glenn Gould", "Goldberg-Variationen"),
        track(4, "Variatio 3 a 1 Clav. Canone all'Unisuono", "Glenn Gould", "Goldberg-Variationen"),
        track(5, "Variatio 4 a 1 Clav.", "Glenn Gould", "Goldberg-Variationen"),
        track(6, "Variatio 5 a 1 ovvero 2 Clav.", "Glenn Gould", "Goldberg-Variationen"),
    )

    @Composable private fun library() = Column(Modifier.statusBarsPadding()) {
        LargeTitle("Bibliothek") {
            IconButton(onClick = {}) { Icon(AppIcons.Search, null, tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = {}) { Icon(AppIcons.Settings, null, tint = MaterialTheme.colorScheme.primary) }
        }
        LibraryOverview(LibraryCounts(songs = 4210, albums = 318, artists = 612, playlists = 14, liked = 230), albums, {}, {}, {})
    }

    @Composable private fun albumScreen() = LazyColumn {
        item { Hero(null, "Goldberg-Variationen", "Johann Sebastian Bach", {}, meta = "1981 · 32 Titel · 51 min") }
        item { ActionRow(goldberg, emptyMap(), false, { _, _, _ -> }) {} }
        goldberg.forEach { t -> item { TrackRow(t, cover = false, number = t.trackNumber, showCredit = false, offlineState = null, hideAlbum = true) {} } }
    }

    @Composable private fun settings() = LazyColumn {
        item {
            app.mymusic.ui.design.StatusCard(true, "Mit deinem NAS verbunden", listOf("4210 Titel in deiner Bibliothek", "Synchronisiert ✓ (14:03)")) {
                androidx.compose.material3.Button(onClick = {}) { androidx.compose.material3.Text("Synchronisieren") }
                androidx.compose.material3.OutlinedButton(onClick = {}) { androidx.compose.material3.Text("Prüfen") }
            }
        }
        item { SettingsOverview {} }
    }

    @Composable private fun home() = LazyColumn(Modifier.statusBarsPadding()) {
        item { LargeTitle("Guten Abend") { IconButton(onClick = {}) { Icon(AppIcons.Settings, null, tint = MaterialTheme.colorScheme.primary) } } }
        item { app.mymusic.ui.smart.DjPrompt("", {}, false, null, {}, {}) }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(listOf("Lieblingssongs" to true, "Goldberg-Variationen" to false), listOf("Gold" to false, "Nocturnes" to false)).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (n, liked) -> app.mymusic.ui.smart.QuickTile(n, null, liked, Modifier.weight(1f)) {} }
                    }
                }
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Deine Mixe") }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(app.mymusic.ui.smart.PresetSamples.size) { i -> val (t, sub, c) = app.mymusic.ui.smart.PresetSamples[i]; app.mymusic.ui.smart.MixCard(t, sub, c.first, c.second) {} }
            }
        }
    }

    private fun episode(n: Int, title: String, position: Long = 0) = app.mymusic.data.db.EpisodeEntity(
        id = "e$n", podcastId = "p", guid = "g$n", title = title, description = null, audioUrl = "", mimeType = null,
        publishedAtMs = 1_796_000_000_000L - n * 86_400_000L, durationSec = 3400, imageUrl = null, positionMs = position, addedAtMs = 0)

    @Composable private fun podcasts() = LazyColumn(Modifier.statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar("Podcasts", {}) }
        item { app.mymusic.ui.design.SectionHeader("Weiterhören") }
        item { app.mymusic.ui.podcast.EpisodeLine(episode(1, "Folge 212: Wie klingt die Zukunft?", 1_200_000), "Hotel Matze", null, null) {} }
        item { app.mymusic.ui.design.SectionHeader("Neue Folgen") }
        item { app.mymusic.ui.podcast.EpisodeLine(episode(2, "Die Musik der Alpen – Jodel, Ländler und Alphorn"), "SRF Musikwelle", null, null) {} }
        item { app.mymusic.ui.podcast.EpisodeLine(episode(3, "Bach für Einsteiger"), "Klassik verstehen", null, null) {} }
    }

    @Test @Config(qualifiers = TITAN) fun titanPodcasts() = shot("titan-4-podcasts") { podcasts() }
    @Test @Config(qualifiers = TITAN) fun titanHome() = shot("titan-0-home") { home() }
    @Test @Config(qualifiers = PHONE) fun phoneHome() = shot("phone-0-home") { home() }
    @Test @Config(qualifiers = TITAN) fun titanLibrary() = shot("titan-1-library") { library() }
    @Test @Config(qualifiers = TITAN) fun titanAlbum() = shot("titan-2-album") { albumScreen() }
    @Test @Config(qualifiers = TITAN) fun titanSettings() = shot("titan-3-settings") { settings() }

    @Composable private fun search() = androidx.compose.foundation.layout.Column {
        app.mymusic.ui.design.LargeTitle("Suchen")
        app.mymusic.ui.smart.BrowseStart(listOf("Einaudi", "Back in Black"), listOf("rock", "klassik", "jazz", "pop"), {}, {}, {})
    }

    @Composable private fun mixHeader() {
        val tracks = listOf(track(1, "Hells Bells", "AC/DC", "Back in Black"), track(2, "Yellow", "Coldplay", "Parachutes"),
            track(3, "Clocks", "Coldplay", "A Rush of Blood"), track(4, "Teardrop", "Massive Attack", "Mezzanine"))
        val mix = app.mymusic.ui.smart.MixUi(app.mymusic.core.recommend.GeneratedPlaylist(app.mymusic.core.recommend.PlaylistSpec(title = "Abends runterkommen"),
            tracks.map { it.id }, 3 * 3600 / 2, emptyList(), emptyMap(), emptyList()), tracks)
        androidx.compose.foundation.layout.Column {
            app.mymusic.ui.design.BackBar("DJ", {})
            app.mymusic.ui.smart.MixHeader(mix)
            app.mymusic.ui.design.PlayButtons({}, {})
        }
    }

    @Composable private fun sheet() = androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        fun A(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, destructive: Boolean = false, onClick: () -> Unit) =
            app.mymusic.ui.design.SheetAction(label, icon, destructive, onClick)
        app.mymusic.ui.design.ActionSheetContent(listOf(
            listOf(A("Zu Playlist hinzufügen", app.mymusic.ui.components.AppIcons.PlaylistAdd) {}, A("Zum Album", app.mymusic.ui.components.AppIcons.Album) {}),
            listOf(A("Mix aus diesem Titel", app.mymusic.ui.components.AppIcons.Spark) {}, A("Als Playlist speichern", app.mymusic.ui.components.AppIcons.Playlist) {}),
            listOf(A("Schlaftimer", app.mymusic.ui.components.AppIcons.Sleep) {}),
            listOf(A("Angaben bearbeiten", app.mymusic.ui.components.AppIcons.Settings) {}, A("Song löschen", app.mymusic.ui.components.AppIcons.Close, destructive = true) {}),
        ), header = { app.mymusic.ui.design.SongSheetHeader(null, "Hells Bells", "AC/DC · Back in Black", favorite = true) }) {}
    }

    private fun ctrack(id: String, album: String, title: String, composer: String, artist: String, no: Int) = track(no, title, artist, album).copy(
        id = id, albumId = album, contributorsJson = app.mymusic.data.db.composerJson(composer))
    private val classical: app.mymusic.ui.classical.ClassicalLibrary get() {
        val ts = listOf(
            ctrack("c1", "k1", "Symphony No. 5 in C minor, Op. 67: I. Allegro con brio", "Ludwig van Beethoven", "Berliner Philharmoniker, Herbert von Karajan", 1),
            ctrack("c2", "k1", "Symphony No. 5 in C minor, Op. 67: II. Andante con moto", "Ludwig van Beethoven", "Berliner Philharmoniker, Herbert von Karajan", 2),
            ctrack("c3", "k2", "Goldberg Variations, BWV 988: Aria", "Johann Sebastian Bach", "Glenn Gould", 1),
            ctrack("c4", "k2", "Goldberg Variations, BWV 988: Variatio 1", "Johann Sebastian Bach", "Glenn Gould", 2),
            ctrack("c5", "k3", "Nocturne in E-flat major, Op. 9 No. 2", "Frédéric Chopin", "Maurizio Pollini", 1),
            ctrack("c6", "k4", "Requiem in D minor, K. 626: I. Introitus", "Wolfgang Amadeus Mozart", "Wiener Philharmoniker", 1),
            ctrack("c7", "k5", "Spiegel im Spiegel", "Arvo Pärt", "Tasmin Little", 1),
        )
        return app.mymusic.ui.classical.ClassicalLibrary.build(ts, listOf(album("k1", "Beethoven: Sinfonien 5 & 7", "Herbert von Karajan", 1963),
            album("k2", "Goldberg-Variationen", "Glenn Gould", 1981), album("k3", "Nocturnes", "Maurizio Pollini", 2005),
            album("k4", "Requiem", "Wiener Philharmoniker", 1987), album("k5", "Alina", "Arvo Pärt", 1999)))
    }
    @Test @Config(qualifiers = TITAN) fun titanClassical() = shot("titan-12-classical") {
        val l = classical
        app.mymusic.ui.classical.ClassicalHomeContent(l, l.works.take(3), {}, {}, { _, _, _ -> })
    }
    @Test @Config(qualifiers = PHONE) fun phoneClassical() = shot("phone-5-classical") {
        val l = classical
        app.mymusic.ui.classical.ClassicalHomeContent(l, l.works.take(3), {}, {}, { _, _, _ -> })
    }
    @Test @Config(qualifiers = TITAN) fun titanSheet() = shot("titan-9-sheet") { sheet() }
    @Test @Config(qualifiers = TITAN) fun titanSearch() = shot("titan-7-search") { search() }
    @Test @Config(qualifiers = TITAN) fun titanMix() = shot("titan-8-mix") { mixHeader() }
    @Test @Config(qualifiers = PHONE) fun phoneMix() = shot("phone-4-mix") { mixHeader() }
    @Test @Config(qualifiers = PHONE) fun phoneLibrary() = shot("phone-1-library") { library() }
    @Test @Config(qualifiers = PHONE) fun phoneAlbum() = shot("phone-2-album") { albumScreen() }

    companion object {
        /** Unihertz Titan 2 Elite: 1080 × 1200 px, about 411 × 457 dp. */
        const val TITAN = "w411dp-h457dp-xhdpi"
        const val PHONE = "w411dp-h891dp-xhdpi"
    }
}
