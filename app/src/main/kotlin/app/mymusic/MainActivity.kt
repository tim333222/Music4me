package app.mymusic

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.ui.library.ArtistScreen
import app.mymusic.ui.library.LibraryScreen
import app.mymusic.ui.library.LibraryViewModel
import app.mymusic.ui.player.MiniPlayer
import app.mymusic.ui.player.NowPlayingScreen
import app.mymusic.ui.player.PlayerViewModel
import app.mymusic.ui.setup.SetupScreen
import app.mymusic.ui.theme.MyMusicTheme
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MyMusicApp).container
        setContent {
            MyMusicTheme {
                val configured by remember { container.settings.config.map<_, Boolean?> { it != null } }
                    .collectAsStateWithLifecycle(initialValue = null)
                when (configured) {
                    null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    false -> SetupScreen()
                    true -> MainUi()
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun MainUi() {
    val library: LibraryViewModel = viewModel()
    val player: PlayerViewModel = viewModel()
    var artistId by rememberSaveable { mutableStateOf<String?>(null) }
    var showPlayer by rememberSaveable { mutableStateOf(false) }

    if (showPlayer) {
        NowPlayingScreen(player, onClose = { showPlayer = false })
        return
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val current = artistId
            if (current == null) LibraryScreen(library, onArtist = { artistId = it })
            else ArtistScreen(library, current, onBack = { artistId = null }, onPlay = { tracks, index, shuffle ->
                player.play(tracks, index, shuffle)
            })
        }
        MiniPlayer(player, onOpen = { showPlayer = true })
    }
}
