package app.mymusic

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.mymusic.ui.player.NowPlaying
import app.mymusic.ui.player.NowPlayingScreen
import app.mymusic.ui.player.PlayerViewModel
import app.mymusic.ui.player.QueueItem
import app.mymusic.ui.settings.SectionScope
import app.mymusic.ui.theme.MyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The player and a settings page as pictures — with the real app behind them (database, settings), no network. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = MyMusicApp::class)
class PlayerScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent { MyMusicTheme(mode = "dark") { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } } }
        compose.mainClock.advanceTimeBy(1500)
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun vm() = PlayerViewModel.also { it.connectToPlayer = false }.let { PlayerViewModel(RuntimeEnvironment.getApplication()) }.also {
        it.preview(NowPlaying(hasMedia = true, title = "Hells Bells", artist = "AC/DC", album = "Back in Black", isPlaying = true,
            positionMs = 83_000, durationMs = 312_000, queueIndex = 0, queueSize = 10, mediaId = "t1",
            upNext = listOf(QueueItem(1, "Shoot to Thrill", "AC/DC", null), QueueItem(2, "What Do You Do for Money Honey", "AC/DC", null))))
    }

    @Composable private fun player() = NowPlayingScreen(vm(), onClose = {}, onRadio = {}, onSaveFromTrack = { _, _ -> })

    @Composable private fun settingsPage() = LazyColumn(Modifier.statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar("Einstellungen", {}) }
        item { app.mymusic.ui.design.LargeTitle("Heim-Sync & NAS") }
        val scope = SectionScope().apply {
            group("Verbindung")
            item { app.mymusic.ui.settings.Action("MyMusic Hub", "http://192.168.1.20:8723") {} }
            item { app.mymusic.ui.settings.Action("Jetzt synchronisieren", "Synchronisiert ✓ (07:12)") {} }
            group("Musik hinzufügen", "Hinzugefügte Songs sind sofort in deiner Bibliothek – aufs NAS kommen sie, sobald du zu Hause bist.")
            item { app.mymusic.ui.settings.Action("Dateien vom Handy …", "Z. B. gekaufte Songs aus „Download“") {} }
            item { app.mymusic.ui.settings.Toggle("Nur über WLAN laden", "Schont dein Datenvolumen", true) {} }
        }
        scope.groups.forEach { g -> item { app.mymusic.ui.settings.SettingsGroup(g) } }
    }

    private fun cleanupVm() = app.mymusic.ui.cleanup.CleanupViewModel(RuntimeEnvironment.getApplication()).also { vm ->
        Thread.sleep(800) // its own first count (empty library) is done; then the sample
        vm.ui.value = app.mymusic.ui.cleanup.CleanupUi(false, app.mymusic.core.tidy.Tidy.health(420, 371, 398, 5200, 310, 46), 2840,
            List(1260) { "Unsortiert/$it.mp3" to "Künstler/2001 – Album/$it.mp3" }, emptyList(), emptyList(), 22, 640, 5200)
    }

    private fun discoverState() {
        val c = (RuntimeEnvironment.getApplication() as MyMusicApp).container
        val r = { id: Long, t: String, a: String, d: String -> app.mymusic.discover.Release(id, t, a, null, d, "album") }
        c.discovery.state.value = app.mymusic.discover.DiscoverState(System.currentTimeMillis(),
            listOf(r(1, "Moon Music", "Coldplay", "2024-10-04"), r(2, "Songs of a Lost World", "The Cure", "2024-11-01"), r(3, "Hit Me Hard", "Billie Eilish", "2024-05-17")),
            listOf(app.mymusic.discover.Gap("Coldplay", 6, 9, listOf(r(4, "Ghost Stories", "Coldplay", "2014-05-16"), r(5, "Mylo Xyloto", "Coldplay", "2011-10-24")))),
            listOf(app.mymusic.discover.Suggestion(9, "Keane", null, "Weil du Coldplay und Snow Patrol hörst")))
    }

    @Test @Config(qualifiers = ScreenshotTest.TITAN) fun titanCleanup() { val vm = cleanupVm(); shot("titan-10-cleanup") { app.mymusic.ui.cleanup.CleanupScreen({}, {}, vm) } }
    @Test @Config(qualifiers = ScreenshotTest.TITAN) fun titanDiscover() { discoverState(); shot("titan-11-discover") { app.mymusic.ui.discover.DiscoverScreen({}, {}, { _, _ -> }) } }
    @Test @Config(qualifiers = ScreenshotTest.TITAN) fun titanPlayer() = shot("titan-5-player") { player() }
    @Test @Config(qualifiers = ScreenshotTest.PHONE) fun phonePlayer() = shot("phone-3-player") { player() }
    @Test @Config(qualifiers = ScreenshotTest.TITAN) fun titanSettingsPage() = shot("titan-6-settings-page") { settingsPage() }
}
