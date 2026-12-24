package app.mymusic.ui.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.backup.BackupManager
import app.mymusic.ui.components.AppIcons
import java.text.DateFormat
import java.util.Date

private val qualities = listOf(
    "original" to "Original (unverändert, beste Qualität)",
    "320" to "Sehr hoch – 320 kbit/s",
    "256" to "Hoch – 256 kbit/s",
    "192" to "Mittel – 192 kbit/s",
    "128" to "Sparsam – 128 kbit/s",
    "96" to "Sehr sparsam – 96 kbit/s",
)
private fun qualityLabel(q: String) = qualities.firstOrNull { it.first == q }?.second ?: q

private fun bytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

private fun date(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

@Composable
fun SettingsScreen(onBack: () -> Unit, onEditServer: () -> Unit, onOpen: (String) -> Unit = {}, vm: SettingsViewModel = viewModel()) {
    // The overview lists the groups; a tap opens one group's page (back closes it again).
    var openSection by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler { if (openSection != null) openSection = null else onBack() }
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val lastSync by vm.lastSync.collectAsStateWithLifecycle()
    val wifiOnly by vm.wifiOnly.collectAsStateWithLifecycle()
    val history by vm.historyCount.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val cache by vm.cacheBytes.collectAsStateWithLifecycle()
    val crash by vm.crashReport.collectAsStateWithLifecycle()
    val pending by vm.pendingOps.collectAsStateWithLifecycle()
    val modelState by vm.modelState.collectAsStateWithLifecycle()
    val feedbackCount by vm.feedbackCount.collectAsStateWithLifecycle()
    val hub by vm.hub.collectAsStateWithLifecycle()
    val hubStatus by vm.hubStatus.collectAsStateWithLifecycle()
    val hubPending by vm.hubPending.collectAsStateWithLifecycle()
    val hubUpload by vm.hubUpload.collectAsStateWithLifecycle()
    val trackCount by vm.trackCount.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val inboxPending by vm.inboxPending.collectAsStateWithLifecycle()
    val coverStats by vm.coverStats.collectAsStateWithLifecycle()
    val (coverCount, coverBytes) = coverStats
    LaunchedEffect(Unit) { vm.refreshCoverStats() }
    var hubDialog by remember { mutableStateOf(false) }
    val pickSongs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.importFiles(uris) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::importFolder) }
    if (hubDialog) {
        var url by remember { mutableStateOf(hub?.url ?: "") }
        var key by remember { mutableStateOf(hub?.key ?: "") }
        AlertDialog(
            onDismissRequest = { hubDialog = false },
            title = { Text("MyMusic Hub (NAS)") },
            text = {
                Column {
                    Text("Adresse deines NAS (Port 8723) und der Kopplungsschlüssel aus dem Log des Hub-Containers.", style = MaterialTheme.typography.bodySmall)
                    androidx.compose.material3.OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("z. B. 192.168.1.20") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    androidx.compose.material3.OutlinedTextField(key, { key = it }, singleLine = true, label = { Text("Kopplungsschlüssel") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { hubDialog = false; vm.saveHub(url, key) }, enabled = url.isNotBlank() && key.length >= 16) { Text("Speichern & testen") } },
            dismissButton = { TextButton(onClick = { hubDialog = false }) { Text("Abbrechen") } },
        )
    }

    var choice by remember { mutableStateOf<ChoiceDialog?>(null) }
    var confirm by remember { mutableStateOf<ConfirmDialog?>(null) }
    var showCrash by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    var textDialog by remember { mutableStateOf<TextDialog?>(null) }
    val aiKeySet by vm.aiKeySet.collectAsStateWithLifecycle()
    textDialog?.let { d ->
        var value by remember(d) { mutableStateOf(d.initial) }
        AlertDialog(
            onDismissRequest = { textDialog = null },
            title = { Text(d.title) },
            text = {
                Column {
                    d.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    androidx.compose.material3.OutlinedTextField(
                        value = value, onValueChange = { value = it }, singleLine = true,
                        visualTransformation = if (d.secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { textDialog = null; d.onSave(value) }) { Text("Speichern") } },
            dismissButton = { TextButton(onClick = { textDialog = null }) { Text("Abbrechen") } },
        )
    }
    var lyricsServerDialog by remember { mutableStateOf(false) }
    if (lyricsServerDialog) {
        var url by remember { mutableStateOf(prefs.lyricsServer) }
        AlertDialog(
            onDismissRequest = { lyricsServerDialog = false },
            title = { Text("Songtext-Server") },
            text = {
                Column {
                    Text("Standard ist das öffentliche LRCLIB. LRCLIB ist Open Source – du kannst es auch selbst betreiben, z. B. per Docker auf deinem NAS, und hier dessen Adresse eintragen.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.material3.OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, label = { Text("Adresse") },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { lyricsServerDialog = false; vm.setLyricsServer(url) }) { Text("Speichern & testen") } },
            dismissButton = { TextButton(onClick = { lyricsServerDialog = false; vm.setLyricsServer("https://lrclib.net") }) { Text("Standard") } },
        )
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri -> uri?.let(vm::exportTo) }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::restoreFrom) }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::setAutoBackupFolder) }

    LaunchedEffect(message, busy) { if (message != null && !busy) { kotlinx.coroutines.delay(5000); vm.message.value = null } }

    choice?.let { c ->
        AlertDialog(
            onDismissRequest = { choice = null },
            title = { Text(c.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    c.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp)) }
                    c.options.forEach { (value, label) ->
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = value == c.current, onClick = { c.onSelect(value); choice = null }).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == c.current, onClick = null)
                            Text(label, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choice = null }) { Text("Schließen") } },
        )
    }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(c.title) },
            text = { Text(c.text) },
            confirmButton = { TextButton(onClick = { confirm = null; c.onConfirm() }) { Text(c.action, color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Abbrechen") } },
        )
    }
    if (showCrash && crash != null) {
        AlertDialog(
            onDismissRequest = { showCrash = false },
            title = { Text("Letzter Absturzbericht") },
            text = { Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) { SelectionContainer { Text(crash!!, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } } },
            confirmButton = { TextButton(onClick = { vm.clearCrashReport(); showCrash = false }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { showCrash = false }) { Text("Schließen") } },
        )
    }
    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text("Verwendete Open-Source-Software") },
            text = {
                Text(
                    "Kotlin, Kotlin Coroutines · AndroidX (Jetpack Compose, Material 3, Room, WorkManager, DataStore, Lifecycle, Activity) · " +
                        "AndroidX Media3 (ExoPlayer, Session, OkHttp) · OkHttp · Coil – alle unter der Apache-Lizenz 2.0.\n\n" +
                        "Die Symbole folgen den Material-Icons (Apache 2.0). Logo und Design sind eigene Werke.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = { TextButton(onClick = { showLicenses = false }) { Text("OK") } },
        )
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // Like iOS: a back link with the name of the page you came from, then a large title.
        app.mymusic.ui.design.BackBar(if (openSection != null) "Einstellungen" else null, onBack = { if (openSection != null) openSection = null else onBack() })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(it, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(12.dp))
            }
        }
        LazyColumn(Modifier.fillMaxSize().widthIn(max = 720.dp)) {
            item(key = "title-${openSection ?: "root"}") { app.mymusic.ui.design.LargeTitle(openSection ?: "Einstellungen") }
            // ------------------------------------------------ server (only without a hub: the old Navidrome login)
            val showServer = hub == null && openSection == "NAS & Sync"
            if (showServer) item { Header("Server") }
            if (showServer) item {
                Info("Verbunden mit", config?.let { "${it.baseUrl} · ${it.username}" + (if (it.insecureHttp) " · unverschlüsselt (HTTP)" else "") + (if (it.trustedFingerprint != null) " · eigenes Zertifikat" else "") } ?: "–")
            }
            if (showServer) item { Action("Verbindung testen", "Prüft Erreichbarkeit und Fähigkeiten des Servers", onClick = { vm.testConnection() }) }
            if (showServer) item { Action("Zugangsdaten ändern", "Adresse, Benutzername oder Passwort", onClick = onEditServer) }

            /** One group's page: shown only when that group is open (the overview lists the groups). */
            fun section(name: String, about: String = "", content: SectionScope.() -> Unit) {
                if (openSection != name) return
                if (about.isNotEmpty()) item(key = "about-$name") { app.mymusic.ui.design.GroupCaption(about) }
                val scope = SectionScope().apply(content)
                scope.groups.filter { it.rows.isNotEmpty() }.forEachIndexed { gi, g ->
                    item(key = "g-$name-$gi") { SettingsGroup(g) }
                }
                item(key = "end-$name") { Spacer(Modifier.height(32.dp)) }
            }
            // ------------------------------------------------ overview: status at a glance, then the groups
            if (openSection == null) item {
                app.mymusic.ui.design.StatusCard(
                    ok = hub != null, title = if (hub != null) "Mit deinem NAS verbunden" else "Noch kein NAS verbunden",
                    details = listOfNotNull("$trackCount Titel in deiner Bibliothek", hubStatus, if (hubPending > 0) "$hubPending Änderungen warten auf den Sync" else null),
                ) {
                    if (hub != null) androidx.compose.material3.Button(onClick = { vm.hubSyncNow() }) { Text("Synchronisieren") }
                    else androidx.compose.material3.Button(onClick = { hubDialog = true }) { Text("NAS verbinden") }
                    androidx.compose.material3.OutlinedButton(onClick = { onOpen("check") },
                        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Prüfen") }
                }
            }
            update?.let { u ->
                if (openSection == null) item {
                    app.mymusic.ui.design.InsetGroup {
                        app.mymusic.ui.design.NavRow(AppIcons.Download, "Update installieren", "Version 1.${u.build} ist bereit", badge = app.mymusic.ui.design.Ds.Green, divider = false) { vm.installUpdate() }
                    }
                }
            }
            if (openSection == null) item { SettingsOverview { openSection = it } }
            // ------------------------------------------------ home sync
            section("NAS & Sync", "Dein NAS ist der Mittelpunkt: Von hier kommen Musik und Daten für alle Geräte.") {
            group("Verbindung")
            item { Action("MyMusic Hub", hub?.url ?: "Nicht eingerichtet – tippen zum Verbinden") { hubDialog = true } }
            if (hub != null) {
                item {
                    Action("Jetzt synchronisieren", (hubStatus ?: "Noch nicht synchronisiert") + if (hubPending > 0) " · $hubPending Änderungen warten" else "") { vm.hubSyncNow() }
                }
                group("Musik hinzufügen", "Hinzugefügte Songs sind sofort in deiner Bibliothek und abspielbar – auch unterwegs. Aufs NAS kommen sie von selbst, sobald du zu Hause bist.")
                item { Action("Dateien vom Handy …", "Z. B. gekaufte Songs aus „Download“") { pickSongs.launch(arrayOf("audio/*")) } }
                item { Action("Ganzen Ordner vom Handy …", "Alle Musikdateien darin, auch in Unterordnern") { pickFolder.launch(null) } }
                if (inboxPending > 0) item { Info("Warten aufs NAS", "$inboxPending ${if (inboxPending == 1) "Song" else "Songs"} – werden hochgeladen, sobald der Hub erreichbar ist") }
                group("Erstbefüllung & Cover")
                item {
                    val up = hubUpload
                    Action("Musik auf den Hub hochladen", if (up != null) "Läuft: ${up.first} von ${up.second} Titeln" else
                        "Lädt nur, was dem Hub fehlt – " + (if (wifiOnly) "nur im WLAN" else "auch mobil, nie im Roaming") + ", setzt nach Unterbrechungen fort") { vm.hubUploadMusic() }
                }
                item { Action("Alle Cover aufs Handy laden", "$coverCount Cover gespeichert · ${bytes(coverBytes)} – damit sie auch unterwegs überall erscheinen") { vm.prefetchCovers() } }
                group()
                item { Info("Was synchronisiert wird", "Musikdateien (Erstbefüllung), korrigierte Angaben, 😊/🙁-Bewertungen, Hörverlauf und gelöschte Songs – automatisch im Hintergrund. Gelöschte Songs landen auf dem NAS 30 Tage im Papierkorb.") }
            }
            group("Mobile Daten", "Ohne diesen Schalter läuft alles im Hintergrund nur im WLAN. Streamen geht immer.")
            item {
                Toggle("Mobile Daten nutzen", "Sync, Hochladen, Downloads, Cover, Sammlung prüfen und Entdecken auch unterwegs – nie im Roaming", !wifiOnly) { vm.setWifiOnly(!it) }
            }

            }

            // ------------------------------------------------ library
            section("Sammlung", "Deine Sammlung sauber halten und die Bibliothek neu aufbauen.") {
            group("Sammlung")
            item { Action("Sammlung prüfen", "Song für Song mit Deezer, Apple Music und MusicBrainz abgleichen: richtige Titel, Nummern, Jahre, Cover") { onOpen("check") } }
            item { Action("Aufräumen", "Gesundheitswert, Doppelte, Qualität – und alles sauber in die Dateien und Ordner auf dem NAS") { onOpen("cleanup") } }
            item { Action("Künstler neu berechnen", "Erkennung und Sortierung lokal neu aufbauen (ohne Netz)", onClick = { vm.rebuildArtists() }) }
            item { Action("Musikquellen", "Jamendo, Internet Archive, Radio – in der Suche streamen, Freies in deine Bibliothek übernehmen") { onOpen("sources") } }
            if (hub == null) group("Server")
            if (hub == null) item {
                Action("Jetzt aktualisieren", lastSync?.let { "Zuletzt: ${date(it.lastSyncAtMs)} · ${it.tracks} Titel · ${it.artists} Künstler" } ?: "Noch nie synchronisiert", onClick = { vm.syncNow() })
            }
            if (hub == null) item {
                val label = when (prefs.autoSyncHours) { 0 -> "Aus"; 6 -> "Alle 6 Stunden"; 12 -> "Alle 12 Stunden"; 24 -> "Täglich"; 168 -> "Wöchentlich"; else -> "Alle ${prefs.autoSyncHours} h" }
                Action("Automatisch aktualisieren", "$label · " + (if (wifiOnly) "nur im WLAN" else "WLAN oder mobil") + " und bei ausreichend Akku") {
                    choice = ChoiceDialog("Automatisch aktualisieren", prefs.autoSyncHours.toString(),
                        listOf("0" to "Aus", "6" to "Alle 6 Stunden", "12" to "Alle 12 Stunden", "24" to "Täglich", "168" to "Wöchentlich"),
                        hint = "Neue Titel und Änderungen auf dem Server werden im Hintergrund übernommen; Offline-Musik wird dabei mit abgeglichen.") { v -> vm.update { it.copy(autoSyncHours = v.toInt()) } }
                }
            }
            if (hub == null) item {
                Action("Ausstehende Server-Aktionen", if (pending == 0) "Alles gesendet ✓" else "$pending warten auf deinen Server (Playlists, Favoriten, Wiedergaben) · tippen zum Senden") { vm.sendPendingNow() }
            }
            group("Playlists")
            item {
                Toggle("Wöchentliche Playlists", "„Weekly Top Hits“ und „Long Time No Hear“ auf deinem Server, jede Woche neu" +
                    (if (prefs.weeklyUpdatedAtMs > 0) " · zuletzt ${date(prefs.weeklyUpdatedAtMs)}" else ""), prefs.weeklyPlaylists) { v -> vm.update { it.copy(weeklyPlaylists = v) } }
            }
            if (prefs.weeklyPlaylists) item { Action("Wochen-Playlists jetzt aktualisieren", null) { vm.refreshWeeklyNow() } }

            // ------------------------------------------------ playback
            }
            section("Wiedergabe", "Wie Musik bei dir läuft – und was der Player alles kann.") {
            if (hub == null) item {
                Action("Streaming-Qualität im WLAN", qualityLabel(prefs.streamQualityWifi)) {
                    choice = ChoiceDialog("Streaming-Qualität im WLAN", prefs.streamQualityWifi, qualities, hint = transcodeHint) { v -> vm.update { it.copy(streamQualityWifi = v) } }
                }
            }
            if (hub == null) item {
                Action("Streaming-Qualität über Mobilfunk", qualityLabel(prefs.streamQualityMobile)) {
                    choice = ChoiceDialog("Streaming-Qualität über Mobilfunk", prefs.streamQualityMobile, qualities, hint = transcodeHint) { v -> vm.update { it.copy(streamQualityMobile = v) } }
                }
            }
            if (hub == null) item { Toggle("Wiedergaben an den Server melden", "Hält die Wiedergabezähler auf dem Server aktuell", prefs.scrobble) { v -> vm.update { it.copy(scrobble = v) } } }
            group("Klang")
            item { Toggle("Gleiche Lautstärke", "Laute und leise Aufnahmen klingen gleich laut (nutzt die ReplayGain-Angaben deiner Dateien)", prefs.evenLoudness) { v -> vm.update { it.copy(evenLoudness = v) } } }
            item { Toggle("Sanfte Übergänge im DJ-Mix", "Songs blenden ineinander über wie bei einem DJ – Alben laufen unverändert", prefs.djTransitions) { v -> vm.update { it.copy(djTransitions = v) } } }
            group("Immer an")
            item { Info("Lückenlose Wiedergabe", "Alben wie Live-Mitschnitte laufen ohne Pause durch") }
            item { Info("♥ in der Mitteilung", "Auf dem Sperrbildschirm, in der Mitteilung und auf der Uhr: ein Tipp aufs Herz macht den Song zum Lieblingssong") }
            item { Info("Widget", "Halte den Startbildschirm gedrückt → Widgets → MyMusic: Cover, Pause, Weiter und ein DJ-Knopf") }
            item { Info("Schlaftimer", "Im Player unten in der Mitte (☾): nach Minuten, am Ende des Titels oder des Albums – die Musik blendet 30 Sekunden lang sanft aus") }
            item { Info("Gesten im Player", "Cover nach links/rechts wischen: nächster/vorheriger Titel · nach oben: Songtext · nach unten: schließen. Mini-Player nach oben schieben öffnet den Player.") }

            // ------------------------------------------------ downloads
            }
            section("Offline & Downloads", "Offline-Musik verwalten, Speicher freigeben") {
            item { Info("Auf dem Gerät", "${downloads.completed} Titel · ${bytes(downloads.bytesOnDevice)}" + if (downloads.pending > 0) " · ${downloads.pending} werden geladen" else "") }
            item { Action("Offline-Bibliothek verwalten", "Was auf dem Gerät ist, Regeln, Speicher freigeben") { onOpen("offline") } }
            if (hub == null) item {
                Action("Download-Qualität", qualityLabel(prefs.downloadQuality)) {
                    choice = ChoiceDialog("Download-Qualität", prefs.downloadQuality, qualities,
                        hint = "Gilt für neue Downloads. Kleinere Qualität spart viel Speicher. $transcodeHint") { v -> vm.update { it.copy(downloadQuality = v) } }
                }
            }

            // ------------------------------------------------ appearance
            }
            section("Darstellung", "Hell/Dunkel, Farben vom Hintergrundbild, Songtexte, Erklärungen") {
            item {
                val label = when (prefs.themeMode) { "light" -> "Hell"; "dark" -> "Dunkel"; else -> "Wie das System" }
                Action("Design", label) {
                    choice = ChoiceDialog("Design", prefs.themeMode, listOf("system" to "Wie das System", "light" to "Hell", "dark" to "Dunkel")) { v -> vm.update { it.copy(themeMode = v) } }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) item {
                Toggle("Farben vom Hintergrundbild", "Material You statt der MyMusic-Farben", prefs.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
            }
            group("Songtexte")
            item { Toggle("Große Songtexte", "Bessere Lesbarkeit, z. B. im Auto-Halter", prefs.lyricsLarge) { v -> vm.update { it.copy(lyricsLarge = v) } } }
            item {
                Toggle("Songtexte aus dem Internet (LRCLIB)", "Wenn dein Server keine hat. Gesendet werden nur Künstler, Titel, Album und Länge an lrclib.net.",
                    prefs.onlineLyrics) { v -> vm.update { it.copy(onlineLyrics = v) } }
            }
            if (prefs.onlineLyrics) {
                item { Action("Songtext-Server", prefs.lyricsServer + " · tippen zum Ändern") { lyricsServerDialog = true } }
                item { Action("Songtext-Server testen", "Prüft, ob der Dienst gerade antwortet") { vm.testLyricsServer() } }
            }
            group("Mixe")
            item { Toggle("Begründungen in Mixen zeigen", "Warum ist ein Titel im Mix? z. B. „früher 8× gehört“", prefs.showReasons) { v -> vm.update { it.copy(showReasons = v) } } }

            // ------------------------------------------------ AI DJ
            }
            section("DJ & KI", "Der DJ mischt aus deiner Sammlung – auf Zuruf, nach Stimmung, endlos.") {
            group("Mixe")
            item { Toggle("Endlos-DJ", "Geht ein DJ-Mix zu Ende, kommen passende neue Songs dazu – wie Autoplay bei Apple Music", prefs.endlessDj) { v -> vm.update { it.copy(endlessDj = v) } } }
            item { Info("😊 / 🙁 nur in DJ-Mixen", "Damit sagst du dem DJ, ob ein Song zu einem Mix passt. Er lernt daraus nur für diese Art Mix – sonst wird die Bewertung nirgends angezeigt oder verwendet.") }
            group("KI auf dem Handy")
            item {
                val st = modelState
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("KI auf dem Handy (offline)", style = MaterialTheme.typography.bodyLarge)
                    Text("Ein echtes Sprachmodell (Qwen3, 1,7 Mrd. Parameter) direkt auf deinem Handy: versteht freie Wünsche, kennt deine Künstler – ohne Internet, ohne Server, nichts verlässt das Gerät.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when (st) {
                        is app.mymusic.ai.LocalModel.State.Missing -> {
                            androidx.compose.material3.Button(onClick = { vm.downloadModel(mobile = true) }) { Text("Herunterladen (ca. 1 GB, auch mobil)") }
                            TextButton(onClick = { vm.downloadModel(mobile = false) }) { Text("Lieber nur im WLAN laden") }
                            Text("Über mobile Daten nie im Roaming.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        is app.mymusic.ai.LocalModel.State.Downloading -> {
                            LinearProgressIndicator(progress = { if (st.total > 0) st.done.toFloat() / st.total else 0f }, modifier = Modifier.fillMaxWidth())
                            Text("${st.done / 1_000_000} von ${st.total / 1_000_000} MB · läuft auch, wenn du die App schließt", style = MaterialTheme.typography.bodySmall)
                            if (st.waitingForWifi) {
                                Text("Wartet auf WLAN.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                androidx.compose.material3.Button(onClick = { vm.downloadModel(mobile = true) }) { Text("Jetzt über mobile Daten laden") }
                            }
                            TextButton(onClick = { vm.deleteModel() }) { Text("Abbrechen") }
                        }
                        is app.mymusic.ai.LocalModel.State.Ready -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Für den DJ verwenden", modifier = Modifier.weight(1f))
                                Switch(checked = prefs.aiLocal, onCheckedChange = { v -> vm.update { it.copy(aiLocal = v) } })
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                androidx.compose.material3.FilledTonalButton(onClick = { vm.testLocalModel() }) { Text("KI testen") }
                                TextButton(onClick = { vm.deleteModel() }) { Text("Modell löschen", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                        is app.mymusic.ai.LocalModel.State.Failed -> {
                            Text(st.reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            androidx.compose.material3.Button(onClick = { vm.downloadModel(mobile = true) }) { Text("Erneut versuchen") }
                        }
                    }
                }
            }
            group("Alternativ")
            item {
                Toggle("Alternativ: KI über Server oder Cloud",
                    "Versteht freie Wünsche wie „Playlist für mit Papa im Auto“. Gesendet werden nur dein Wunsch und eine Zusammenfassung deiner Bibliothek (Anzahl Titel je Jahrzehnt und Genre) – keine Titel, kein Hörverlauf. Ohne Verbindung übernimmt der eingebaute DJ.",
                    prefs.aiEnabled) { v -> vm.update { it.copy(aiEnabled = v) } }
            }
            if (prefs.aiEnabled) {
                item {
                    Action("Anbieter", if (prefs.aiKind == "anthropic") "Claude (Anthropic)" else "OpenAI-kompatibel (OpenAI, OpenRouter, Ollama, LM Studio …)") {
                        choice = ChoiceDialog("Anbieter", prefs.aiKind, listOf("anthropic" to "Claude (Anthropic)", "openai" to "OpenAI-kompatibel – auch Ollama auf deinem NAS"),
                            hint = "Mit Ollama auf deinem NAS bleibt alles in deinem Zuhause.") { v -> vm.setAiKind(v) }
                    }
                }
                item { Action("Adresse", prefs.aiBaseUrl) { textDialog = TextDialog("Adresse", prefs.aiBaseUrl, "z. B. https://api.openai.com oder http://nas.local:11434") { v -> vm.update { it.copy(aiBaseUrl = v.trim().trimEnd('/')) } } } }
                item { Action("Modell", prefs.aiModel) { textDialog = TextDialog("Modell", prefs.aiModel, if (prefs.aiKind == "anthropic") "z. B. claude-haiku-5-5 (schnell) oder claude-sonnet-5-5" else "z. B. gpt-4o-mini oder llama3.1") { v -> vm.update { it.copy(aiModel = v.trim()) } } } }
                item {
                    Action("API-Schlüssel", if (aiKeySet) "Gesetzt · verschlüsselt gespeichert, nie in Sicherungen" else if (prefs.aiKind == "anthropic") "Nicht gesetzt – erforderlich" else "Nicht gesetzt (für Ollama meist nicht nötig)") {
                        textDialog = TextDialog("API-Schlüssel", "", "Leer lassen und speichern entfernt den Schlüssel", secret = true) { v -> vm.setAiKey(v) }
                    }
                }
                item { Action("KI-DJ testen", "Schickt eine Beispielanfrage und zeigt die Antwort") { vm.testAi() } }
            }

            // ------------------------------------------------ intelligence & privacy
            }
            section("Privatsphäre", "Was gespeichert wird und was der DJ gelernt hat. Alles bleibt bei dir.") {
            item { Info("Alles bleibt auf deinem Gerät", "Empfehlungen, DJ und Suche laufen offline. Einzige Ausnahme, abschaltbar: Songtext-Anfragen an LRCLIB (nur Künstler, Titel, Album, Länge). Keine Werbung, kein Tracking.") }
            item {
                Info("Was der DJ von dir gelernt hat", "$feedbackCount Bewertungen (😊/🙁 in DJ-Mixen) · dazu dein Hörverlauf: was du wann hörst, komplett hörst oder überspringst. Alles bleibt auf dem Gerät.")
            }
            if (feedbackCount > 0) item {
                Danger("Bewertungen zurücksetzen", "Der DJ vergisst deine 😊/🙁 und lernt neu") {
                    confirm = ConfirmDialog("Bewertungen zurücksetzen?", "Alle $feedbackCount Bewertungen werden gelöscht. Tipp: Vorher eine Sicherung erstellen.", "Zurücksetzen") { vm.clearFeedback() }
                }
            }
            group("Hörverlauf")
            item { Toggle("Hörverlauf für Empfehlungen nutzen", "$history Hörereignisse gespeichert", prefs.useHistory) { v -> vm.update { it.copy(useHistory = v) } } }
            item {
                Danger("Hörverlauf löschen", "Empfehlungen starten danach wieder bei null") {
                    confirm = ConfirmDialog("Hörverlauf löschen?", "Alle $history Hörereignisse werden gelöscht. Tipp: Vorher eine Sicherung erstellen.", "Löschen") { vm.clearHistory() }
                }
            }
            group("Speicher")
            item { Action("Zwischenspeicher leeren", "Songtexte & Cover · ${bytes(cache)} · Offline-Musik bleibt erhalten", onClick = { vm.clearCaches() }) }

            // ------------------------------------------------ backup
            }
            section("Datensicherung", "Sichern, wiederherstellen, automatische Sicherung") {
            item {
                Info("Was gesichert wird", "Hörverlauf, Künstler-Korrekturen, Offline-Auswahl, Podcast-Abos mit Hörfortschritt und alle Einstellungen – ohne Passwort. " +
                    (if (prefs.lastBackupAtMs > 0) "Letzte Sicherung: ${date(prefs.lastBackupAtMs)}." else "Noch keine Sicherung.") +
                    (prefs.lastBackupError?.let { " Letzter Fehler: $it" } ?: ""))
            }
            group("Sichern")
            item { Action("Jetzt sichern …", "Datei speichern, z. B. in Downloads, Google Drive oder auf deinem NAS") { exportLauncher.launch(BackupManager.suggestedName()) } }
            item { Action("Sicherung wiederherstellen …", "Führt zusammen – nichts Bestehendes wird gelöscht") { restoreLauncher.launch(arrayOf("*/*")) } }
            group("Automatisch")
            item {
                val mode = when (prefs.autoBackup) { "daily" -> "Täglich"; "weekly" -> "Wöchentlich"; else -> "Aus" }
                Action("Automatische Sicherung", if (prefs.autoBackupFolder == null) "Aus – tippe, um einen Ordner zu wählen" else "$mode · die letzten 7 bleiben erhalten") {
                    if (prefs.autoBackupFolder == null) folderLauncher.launch(null)
                    else choice = ChoiceDialog("Automatische Sicherung", prefs.autoBackup, listOf("off" to "Aus", "daily" to "Täglich", "weekly" to "Wöchentlich")) { v -> vm.update { it.copy(autoBackup = v) } }
                }
            }
            if (prefs.autoBackupFolder != null) {
                item { Action("Sicherungsordner ändern", prefs.autoBackupFolder?.let { Uri_decode(it) } ?: "") { folderLauncher.launch(null) } }
                item { Action("Jetzt in den Ordner sichern", null, onClick = { vm.backupToFolderNow() }) }
            }

            // ------------------------------------------------ about
            }
            section("Über MyMusic", "Version, Absturzbericht, Lizenzen") {
            item { Info("Version", "${vm.version} · Kotlin · Jetpack Compose · Media3") }
            item { Action("Nach Updates suchen", "Installiert: Version ${vm.installedVersion} · neue Versionen kommen direkt von GitHub") { vm.checkUpdate() } }
            if (crash != null) item { Action("Letzten Absturzbericht anzeigen", "Zum Kopieren und Weiterleiten") { showCrash = true } }
            item { Action("Open-Source-Lizenzen", null) { showLicenses = true } }

            // ------------------------------------------------ danger zone
            }
            section("Zurücksetzen", "Alles auf diesem Gerät löschen") {
            item {
                Danger("Server entfernen & alle Daten löschen", "Zugangsdaten, Bibliothek, Hörverlauf, Offline-Musik") {
                    confirm = ConfirmDialog(
                        "Wirklich alles löschen?",
                        "Zugangsdaten, Bibliothek, Hörverlauf, Korrekturen und alle Offline-Titel werden von diesem Gerät gelöscht. Auf deinem Server bleibt alles erhalten. Tipp: Vorher „Jetzt sichern“.",
                        "Alles löschen",
                    ) { vm.removeServerAndData() }
                }
            }
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }
}

private const val transcodeHint = "Gilt nur, wenn dein Server umwandeln kann (Navidrome mit ffmpeg). Bei umgewandelten Streams kann Vorspulen eingeschränkt sein."

private fun Uri_decode(s: String) = runCatching { java.net.URLDecoder.decode(s.substringAfterLast("/"), "UTF-8") }.getOrDefault(s)

private class ChoiceDialog(val title: String, val current: String, val options: List<Pair<String, String>>, val hint: String? = null, val onSelect: (String) -> Unit)
private class TextDialog(val title: String, val initial: String, val hint: String? = null, val secret: Boolean = false, val onSave: (String) -> Unit)
private class ConfirmDialog(val title: String, val text: String, val action: String, val onConfirm: () -> Unit)

@Composable
private fun Header(text: String, open: Boolean? = null, about: String = "", onClick: (() -> Unit)? = null) {
    Column(if (onClick != null) Modifier.fillMaxWidth().clickable(onClick = onClick) else Modifier) {
        HorizontalDivider(Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = if (open == null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            if (open != null) Text(if (open) "▲" else "▼", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open == false && about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp))
    }
}

@Composable
internal fun Action(title: String, subtitle: String?, color: Color = Color.Unspecified, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 13.dp, bottom = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else color)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Icon(AppIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), modifier = Modifier.size(20.dp))
        }
        if (!LocalLastRow.current) HorizontalDivider(Modifier.padding(start = 20.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun Danger(title: String, subtitle: String?, onClick: () -> Unit) = Action(title, subtitle, MaterialTheme.colorScheme.error, onClick)

@Composable
internal fun Info(title: String, text: String) {
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!LocalLastRow.current) HorizontalDivider(Modifier.padding(start = 20.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun Toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Switch(checked = checked, onCheckedChange = onChange,
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = app.mymusic.ui.design.Ds.Green, checkedThumbColor = Color.White))
        }
        if (!LocalLastRow.current) HorizontalDivider(Modifier.padding(start = 20.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** One entry of the settings overview. */
internal data class SettingsEntry(val name: String, val about: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val color: Color)

/** The settings, grouped like on an iPhone — names and descriptions in plain words. */
internal val SettingsGroups: List<Pair<String, List<SettingsEntry>>> = listOf(
    "Deine Musik" to listOf(
        SettingsEntry("NAS & Sync", "NAS verbinden, Musik hinzufügen, Cover", AppIcons.Server, app.mymusic.ui.design.Ds.Blue),
        SettingsEntry("Sammlung", "Prüfen und aufräumen, Musikquellen", AppIcons.Library, app.mymusic.ui.design.Ds.Pink),
        SettingsEntry("Offline & Downloads", "Musik ohne Internet", AppIcons.DownloadDone, app.mymusic.ui.design.Ds.Green),
    ),
    "Hören" to listOf(
        SettingsEntry("Wiedergabe", "Schlaftimer, Gesten, lückenlos", AppIcons.Speaker, app.mymusic.ui.design.Ds.Orange),
        SettingsEntry("DJ & KI", "Endlos-DJ, KI auf dem Handy", AppIcons.Spark, app.mymusic.ui.design.Ds.Purple),
        SettingsEntry("Darstellung", "Hell oder dunkel, Songtexte", AppIcons.Palette, app.mymusic.ui.design.Ds.Indigo),
    ),
    "Daten" to listOf(
        SettingsEntry("Privatsphäre", "Was gespeichert und gelernt wird", AppIcons.Lock, app.mymusic.ui.design.Ds.Gray),
        SettingsEntry("Datensicherung", "Sichern und wiederherstellen", AppIcons.Cloud, app.mymusic.ui.design.Ds.Teal),
        SettingsEntry("Über MyMusic", "Version, Updates, Lizenzen", AppIcons.Info, app.mymusic.ui.design.Ds.Gray),
        SettingsEntry("Zurücksetzen", "Alles auf diesem Gerät löschen", AppIcons.Warning, app.mymusic.ui.design.Ds.Red),
    ),
)

@Composable
internal fun SettingsOverview(onOpen: (String) -> Unit) {
    Column(Modifier.padding(bottom = 24.dp)) {
        SettingsGroups.forEach { (title, group) ->
            Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 2.dp))
            app.mymusic.ui.design.InsetGroup {
                group.forEachIndexed { i, e ->
                    app.mymusic.ui.design.NavRow(e.icon, e.name, e.about, badge = e.color, divider = i < group.lastIndex) { onOpen(e.name) }
                }
            }
        }
    }
}

/** Rows of a settings page, gathered into iOS-style cards ("groups") with a small title above and a note below. */
internal class SectionScope {
    class Group(val title: String?, val footer: String?) { val rows = ArrayList<@Composable () -> Unit>() }
    val groups = ArrayList<Group>()
    fun group(title: String? = null, footer: String? = null) { groups += Group(title, footer) }
    @Suppress("UNUSED_PARAMETER")
    fun item(key: Any? = null, content: @Composable () -> Unit) { if (groups.isEmpty()) groups += Group(null, null); groups.last().rows += content }
}

/** True for the last row of a card: it draws no hairline below itself. */
private val LocalLastRow = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun SettingsGroup(g: SectionScope.Group) {
    Column {
        g.title?.let {
            Text(it.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 2.dp))
        }
        app.mymusic.ui.design.InsetGroup {
            g.rows.forEachIndexed { i, row -> androidx.compose.runtime.CompositionLocalProvider(LocalLastRow provides (i == g.rows.lastIndex)) { row() } }
        }
        g.footer?.let { app.mymusic.ui.design.GroupCaption(it) }
    }
}
