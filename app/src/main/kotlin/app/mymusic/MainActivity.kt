package app.mymusic

import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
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
import app.mymusic.ui.library.DetailScreen
import app.mymusic.ui.library.LibraryViewModel
import app.mymusic.ui.library.PlayAction
import app.mymusic.ui.library.Section
import app.mymusic.ui.library.SectionScreen
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.unit.dp
import app.mymusic.ui.player.MiniPlayer
import app.mymusic.ui.player.NowPlayingScreen
import app.mymusic.ui.player.PlayerViewModel
import app.mymusic.ui.setup.SetupScreen
import app.mymusic.ui.smart.SmartViewModel
import app.mymusic.ui.theme.MyMusicTheme
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleVoice(intent)
    }

    /** "Spiele … auf MyMusic": the query goes to the playback service, which asks the DJ (same as in the car). */
    private fun handleVoice(intent: android.content.Intent?) {
        if (intent?.action != android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty()
        androidx.lifecycle.ViewModelProvider(this)[app.mymusic.ui.player.PlayerViewModel::class.java].playFromSearch(query)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleVoice(intent)
        val container = (application as MyMusicApp).container
        setContent {
            val prefs by container.settings.prefs.collectAsStateWithLifecycle(initialValue = app.mymusic.data.settings.AppPrefs())
            MyMusicTheme(mode = prefs.themeMode, dynamic = prefs.dynamicColor) {
              androidx.compose.runtime.CompositionLocalProvider(app.mymusic.ui.theme.LocalAppPrefs provides prefs) {
                // One surface under everything: guarantees readable default text/icon colours in light AND dark mode.
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CrashNotice()
                    // NAS only: the app is set up once it knows your MyMusic Hub (an old server login still counts until the hub takes over).
                    val configured by remember {
                        kotlinx.coroutines.flow.combine(container.settings.config, container.settings.hub) { c, h -> (c != null || h != null) as Boolean? }
                    }.collectAsStateWithLifecycle(initialValue = null)
                    when (configured) {
                        null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        false -> app.mymusic.ui.setup.HubSetupScreen()
                        true -> MainUi()
                    }
                }
              }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun MainUi() {
    val library: LibraryViewModel = viewModel()
    val player: PlayerViewModel = viewModel()
    val smart: SmartViewModel = viewModel()
    var sectionName by rememberSaveable { mutableStateOf(Section.HOME.name) }
    val section = Section.valueOf(sectionName)
    // Small back stack of detail routes ("artist:ID", "album:ID", "playlist:ID"), saved as one string.
    var stackRaw by rememberSaveable { mutableStateOf("") }
    val stack = stackRaw.split('\n').filter { it.isNotEmpty() }
    val open: (String) -> Unit = { route -> stackRaw = (stack + route).joinToString("\n") }
    val back: () -> Unit = { stackRaw = stack.dropLast(1).joinToString("\n") }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    // Keeps scroll positions (and other UI state) of screens that are temporarily not shown, e.g. the album
    // grid while an album is open — so going back returns exactly where you were.
    val screenStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    // A tap on "Neu von deinen Künstlern" (notification) or the widget's buttons opens the right place.
    LaunchedEffect(Unit) {
        app.mymusic.discover.DiscoveryWorker.schedule(context)
        val activity = context as? android.app.Activity
        activity?.intent?.getStringExtra("open")?.let { route ->
            activity.intent.removeExtra("open")
            if (route == "player") showPlayer = true else open(route)
        }
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // "Angaben korrigieren" / "Song löschen" — also over the player (that's where you notice a wrong label).
    var editing by remember { mutableStateOf<app.mymusic.data.db.TrackEntity?>(null) }
    var deleting by remember { mutableStateOf<app.mymusic.data.db.TrackEntity?>(null) }
    var adding by remember { mutableStateOf<app.mymusic.data.db.TrackEntity?>(null) }
    adding?.let { t -> app.mymusic.ui.components.AddToPlaylistDialog(t, library, onDismiss = { adding = null }) { msg -> adding = null; player.message.value = msg } }
    val uiScope = rememberCoroutineScope()
    editing?.let { t -> app.mymusic.ui.components.EditTrackDialog(t, library, onDismiss = { editing = null }) { msg -> editing = null; player.message.value = msg } }
    deleting?.let { t ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("„${t.title}“ löschen?") },
            text = { Text("Der Song verschwindet aus der App. Beim nächsten Heim-Sync wird die Datei auch auf dem NAS gelöscht (dort 30 Tage im Papierkorb).") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { deleting = null; library.deleteTrack(t) { msg -> player.message.value = msg } }) { Text("Löschen", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { deleting = null }) { Text("Abbrechen") } },
        )
    }

    // Once a day, quietly: is there a newer MyMusic on GitHub?
    LaunchedEffect(Unit) {
        val u = (context.applicationContext as MyMusicApp).container.updater.checkDaily()
        if (u != null) player.message.value = "Neue Version 1.${u.build} verfügbar – Einstellungen → „Update installieren“"
    }

    if (showPlayer) {
        NowPlayingScreen(player, onClose = { showPlayer = false }, onEditInfo = { id -> uiScope.launch { library.trackById(id)?.let { editing = it } } },
            onTrackAction = { action, id ->
                uiScope.launch {
                    val t = library.trackById(id) ?: return@launch
                    when (action) {
                        "delete" -> deleting = t
                        "playlist" -> adding = t
                        "album" -> t.albumId?.let { a -> showPlayer = false; open("album:$a") }
                    }
                }
            }, onRadio = { id ->
            smart.trackRadio(id) { open("mix"); showPlayer = false }
        }, onSaveFromTrack = { id, title ->
            player.message.value = "Playlist wird gebaut …"
            smart.savePlaylistFromTrack(id, title) { msg -> player.message.value = msg }
        })
        return
    }
    val play: PlayAction = { tracks, index, shuffle -> player.play(tracks, index, shuffle) }
    // The "Klassik" tab is its own world: its DJ, search and mixes only know classical music — and the other tabs never show it.
    val worldContainer = (LocalContext.current.applicationContext as MyMusicApp).container
    LaunchedEffect(section) {
        worldContainer.world.current.value = if (section == Section.CLASSICAL) app.mymusic.world.WorldKind.CLASSICAL else app.mymusic.world.WorldKind.MUSIC
    }
    val select: (Section) -> Unit = { sectionName = it.name; stackRaw = ""; if (it == Section.HOME) smart.refreshHome() }
    val currentTrackId: () -> String? = { player.state.value.mediaId }

    val trackActions = app.mymusic.ui.components.TrackActions(
        playNext = { player.playNext(listOf(it)) },
        enqueue = { player.enqueue(listOf(it)) },
        radio = { t -> smart.trackRadio(t.id) { open("mix") } },
        openAlbum = { id -> open("album:$id") },
        toggleFavorite = { t -> player.toggleFavorite(t.id, t.starred) },
        editInfo = { editing = it },
        delete = { deleting = it },
        addToPlaylist = { adding = it },
    )
    val toast by player.message.collectAsStateWithLifecycle()
    LaunchedEffect(toast) { if (toast != null) { kotlinx.coroutines.delay(2500); player.message.value = null } }

    val coverOverrides by library.coverOverrides.collectAsStateWithLifecycle()
    val trackMenu = remember { app.mymusic.ui.components.TrackMenuState() }
    val missingCovers by (androidx.compose.ui.platform.LocalContext.current.applicationContext as MyMusicApp).container.missingCovers.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(
        app.mymusic.ui.components.LocalTrackActions provides trackActions,
        app.mymusic.ui.components.LocalCoverOverrides provides coverOverrides,
        app.mymusic.ui.components.LocalTrackMenu provides trackMenu,
        app.mymusic.ui.components.LocalMissingCovers provides missingCovers,
    ) {
    app.mymusic.ui.components.TrackMenuSheet()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 600.dp      // tablets, foldables, landscape
            val twoPane = maxWidth >= 840.dp   // list and detail side by side
            Row(Modifier.fillMaxSize()) {
                if (wide) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Spacer(Modifier.height(12.dp))
                        Section.entries.forEach { s ->
                            NavigationRailItem(selected = s == section, onClick = { select(s) }, icon = { Icon(s.icon, null) }, label = { Text(s.label) })
                        }
                        Spacer(Modifier.weight(1f))
                        NavigationRailItem(selected = stack.lastOrNull() == "settings", onClick = { open("settings") },
                            icon = { Icon(app.mymusic.ui.components.AppIcons.Settings, null) }, label = { Text("Einstellungen") })
                    }
                }
                Column(Modifier.weight(1f).fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val top = stack.lastOrNull()
                        if (top == "settings") {
                            app.mymusic.ui.settings.SettingsScreen(onBack = back, onEditServer = { open("setup") }, onOpen = open)
                        } else if (top == "check") {
                            app.mymusic.ui.check.CheckScreen(onBack = back, open = open)
                        } else if (top == "discover") {
                            app.mymusic.ui.discover.DiscoverScreen(onBack = back, open = open, onPlayPreview = { tracks, i -> player.playPreviews(tracks, i) })
                        } else if (top == "review") {
                            app.mymusic.ui.review.ReviewScreen(onBack = back, open = open, onPlay = play)
                        } else if (top == "composers" || top?.startsWith("classical:") == true) {
                            app.mymusic.ui.classical.ClassicalDetail(if (top == "composers") "composers" else top.orEmpty().removePrefix("classical:"), onBack = back, open = open, onPlay = play)
                        } else if (top == "cleanup") {
                            app.mymusic.ui.cleanup.CleanupScreen(onBack = back, open = open)
                        } else if (top == "sources") {
                            app.mymusic.ui.sources.SourcesScreen(onBack = back)
                        } else if (top == "setup") {
                            SetupScreen(onBack = back)
                        } else if (twoPane) {
                            Row(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(0.42f).fillMaxSize()) {
                                    screenStates.SaveableStateProvider("section-${section.name}") { SectionScreen(section, library, smart, currentTrackId, open = { stackRaw = it }, onPlay = play) }
                                }
                                VerticalDivider()
                                Box(Modifier.weight(0.58f).fillMaxSize()) {
                                    if (top != null) screenStates.SaveableStateProvider("detail-${stack.size}-$top") { DetailScreen(top, library, smart, back, open, play) }
                                    else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("Wähle links etwas aus", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        } else if (top != null) {
                            screenStates.SaveableStateProvider("detail-${stack.size}-$top") { DetailScreen(top, library, smart, back, open, play) }
                        } else {
                            screenStates.SaveableStateProvider("section-${section.name}") { SectionScreen(section, library, smart, currentTrackId, open, play) }
                        }
                    }
                    MiniPlayer(player, onOpen = { showPlayer = true }, modifier = if (wide) Modifier.navigationBarsPadding() else Modifier)
                    if (!wide) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Section.entries.forEach { s ->
                                NavigationBarItem(selected = s == section && stack.isEmpty(), onClick = { select(s) }, icon = { Icon(s.icon, null) }, label = { Text(s.label) })
                            }
                        }
                    }
                }
            }
        }
    }
    toast?.let {
        Box(Modifier.fillMaxSize().padding(bottom = 150.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(color = MaterialTheme.colorScheme.inverseSurface, shape = MaterialTheme.shapes.medium) {
                Text(it, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
    }
}

/** After a crash: show what happened so it can be copied and sent. Nothing leaves the device by itself. */
@androidx.compose.runtime.Composable
private fun CrashNotice() {
    val context = LocalContext.current
    var report by remember { mutableStateOf(app.mymusic.diagnostics.CrashReporter.read(context)) }
    val text = report ?: return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { app.mymusic.diagnostics.CrashReporter.clear(context); report = null },
        title = { Text("MyMusic ist zuletzt abgestürzt") },
        text = {
            Column(Modifier.height(320.dp).verticalScroll(rememberScrollState())) {
                Text("Kopier diesen Bericht und schick ihn mir, dann kann ich den Fehler gezielt beheben. Er enthält keine Passwörter.",
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("MyMusic Absturzbericht", text))
            }) { Text("Kopieren") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { app.mymusic.diagnostics.CrashReporter.clear(context); report = null }) { Text("Schließen") }
        },
    )
}
