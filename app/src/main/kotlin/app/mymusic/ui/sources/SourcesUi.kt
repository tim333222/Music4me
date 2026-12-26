package app.mymusic.ui.sources

import app.mymusic.util.safeFlow
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.MyMusicApp
import app.mymusic.data.settings.ServerSettings
import app.mymusic.sources.ExternalTrack
import app.mymusic.sources.SourceConfig
import app.mymusic.sources.SourceRegistry
import app.mymusic.sources.SourceTypes
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import app.mymusic.ui.player.PlayerViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ExternalSearchUi(val query: String = "", val busy: Boolean = false, val results: List<SourceRegistry.SourceResult> = emptyList())

class SourcesViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as MyMusicApp).container
    private val registry = container.sources

    val configs: StateFlow<List<SourceConfig>> = registry.configs.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val webDav: StateFlow<ServerSettings.WebDav?> = container.settings.webDav.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val external = MutableStateFlow(ExternalSearchUi())
    private var searchJob: Job? = null

    fun upsert(c: SourceConfig) = viewModelScope.launch {
        val list = registry.configs.first()
        registry.save(if (list.any { it.id == c.id }) list.map { if (it.id == c.id) c else it } else list + c)
    }

    fun remove(id: String) = viewModelScope.launch { registry.save(registry.configs.first().filterNot { it.id == id }) }

    fun test(c: SourceConfig) = work("${c.name} wird getestet …") {
        "${c.name}: " + kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { registry.create(c).test() }
    }

    fun saveWebDav(d: ServerSettings.WebDav?) = viewModelScope.launch {
        container.settings.saveWebDav(d)
        if (d != null) testWebDav(d)
    }

    fun testWebDav(d: ServerSettings.WebDav) = work("NAS-Ordner wird geprüft …") { container.nasImport.test(d) }

    /** Searches all active sources (after a short pause in typing). */
    fun search(query: String) {
        searchJob?.cancel()
        if (query.trim().length < 2) { external.value = ExternalSearchUi(query); return }
        searchJob = viewModelScope.launch {
            delay(600)
            if (registry.configs.first().none { it.enabled }) { external.value = ExternalSearchUi(query); return@launch }
            external.value = ExternalSearchUi(query, busy = true, results = external.value.results.takeIf { external.value.query == query }.orEmpty())
            external.value = ExternalSearchUi(query, busy = false, results = registry.searchAll(query))
        }
    }

    fun play(t: ExternalTrack, player: PlayerViewModel) = viewModelScope.launch {
        try {
            val r = registry.resolve(t)
            player.playItems(listOf(registry.mediaItem(r)), 0, 0)
        } catch (e: Exception) { message.value = "Abspielen nicht möglich: ${e.message}" }
    }

    fun import(t: ExternalTrack) = work("Wird übernommen …") { container.nasImport.import(t) { p -> message.value = p } }

    private fun work(progress: String, block: suspend () -> String) = viewModelScope.launch {
        busy.value = true
        message.value = progress
        message.value = try { block() } catch (e: Exception) { "Fehler: ${e.message ?: e.javaClass.simpleName}" } finally { busy.value = false }
    }
}

@Composable
private fun MessageBar(vm: SourcesViewModel) {
    val msg by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    LaunchedEffect(msg, busy) { if (msg != null && !busy) { delay(5000); vm.message.value = null } }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    msg?.let {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text(it, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(12.dp))
        }
    }
}

/** Settings → "Musikquellen & NAS-Import". */
@Composable
fun SourcesScreen(onBack: () -> Unit, vm: SourcesViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val configs by vm.configs.collectAsStateWithLifecycle()
    val dav by vm.webDav.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<SourceConfig?>(null) }
    var choosingType by remember { mutableStateOf(false) }
    var davDialog by remember { mutableStateOf(false) }
    val hubOn = (androidx.compose.ui.platform.LocalContext.current.applicationContext as app.mymusic.MyMusicApp).container.hub != null
    val uri = LocalUriHandler.current

    if (choosingType) AlertDialog(
        onDismissRequest = { choosingType = false },
        title = { Text("Quelle hinzufügen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SourceTypes.all.forEach { t ->
                    Column(Modifier.fillMaxWidth().clickable { choosingType = false; editing = SourceConfig(type = t.type, name = t.label) }.padding(vertical = 6.dp)) {
                        Text(t.label, style = MaterialTheme.typography.titleMedium)
                        Text(t.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosingType = false }) { Text("Abbrechen") } },
    )
    editing?.let { c -> SourceEditor(c, onDismiss = { editing = null }, onSave = { vm.upsert(it); editing = null; vm.test(it) }) }
    if (davDialog) WebDavEditor(dav, onDismiss = { davDialog = false }, onSave = { davDialog = false; vm.saveWebDav(it) })

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item {
            Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück") }
                Text("Musikquellen", style = MaterialTheme.typography.headlineMedium)
            }
            Text("Weitere Quellen erscheinen in der Suche unter deinen eigenen Treffern und sind sofort abspielbar. Quellentypen nutzen offizielle, offene " +
                "Schnittstellen; es wird nie Code aus dem Internet ausgeführt. Webseiten-Auslesen sowie YouTube/SoundCloud-Streams sind bewusst nicht dabei.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            MessageBar(vm)
        }
        items(configs, key = { it.id }) { c ->
            var menu by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, style = MaterialTheme.typography.bodyLarge)
                    Text(listOfNotNull(SourceTypes.info(c.type)?.label, c.url.ifBlank { null }, c.collection.ifBlank { null }?.let { "Sammlung: $it" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Switch(checked = c.enabled, onCheckedChange = { vm.upsert(c.copy(enabled = it)) })
                Box {
                    IconButton(onClick = { menu = true }) { Icon(AppIcons.More, "Optionen") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Testen") }, onClick = { menu = false; vm.test(c) })
                        DropdownMenuItem(text = { Text("Bearbeiten") }, onClick = { menu = false; editing = c })
                        DropdownMenuItem(text = { Text("Entfernen", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; vm.remove(c.id) })
                    }
                }
            }
        }
        item {
            Button(onClick = { choosingType = true }, modifier = Modifier.padding(16.dp)) { Icon(AppIcons.Add, null); Text(" Quelle hinzufügen") }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("In deine NAS-Bibliothek übernehmen", style = MaterialTheme.typography.titleLarge)
                Text(if (hubOn) "Bietet eine Quelle einen Titel zum Download an und erlaubt die Lizenz eine Privatkopie (Creative Commons, gemeinfrei), " +
                    "übernimmt „+ Bibliothek“ ihn direkt auf deinen MyMusic Hub (Ordner „Importiert“). Nach etwa einer Minute ist er auf allen Geräten."
                else "Bietet eine Quelle einen Titel zum Download an und erlaubt die Lizenz eine Privatkopie (Creative Commons, gemeinfrei), kannst du ihn " +
                    "in deinen Musik-Ordner übernehmen – per WebDAV, mit Lizenz-Datei daneben. Navidrome nimmt ihn beim nächsten Scan auf, dann ist er auf allen Geräten.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!hubOn) Text(dav?.let { "Ordner: ${it.url} · ${it.user}" } ?: "Noch kein Ordner eingerichtet", style = MaterialTheme.typography.bodyMedium)
                if (!hubOn) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { davDialog = true }) { Text(if (dav == null) "Einrichten" else "Ändern") }
                    dav?.let { d -> TextButton(onClick = { vm.testWebDav(d) }) { Text("Testen") } }
                    dav?.let { TextButton(onClick = { vm.saveWebDav(null) }) { Text("Entfernen") } }
                }
                if (!hubOn) Text("UGREEN: in UGOS unter Dateidienste WebDAV aktivieren. Adresse z. B. https://<NAS>:5006/Musik (der Ordner, den Navidrome scannt).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { uri.openUri("https://devportal.jamendo.com") }) { Text("Jamendo-Client-ID beantragen (kostenlos)") }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun SourceEditor(initial: SourceConfig, onDismiss: () -> Unit, onSave: (SourceConfig) -> Unit) {
    val info = SourceTypes.info(initial.type) ?: return
    var c by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(info.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(info.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(c.name, { c = c.copy(name = it) }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                if ("url" in info.fields) OutlinedTextField(c.url, { c = c.copy(url = it.trim()) }, singleLine = true, label = { Text(if (info.type == "radio") "Stream-Adresse oder .m3u/.pls" else "Adresse (https://…)") }, modifier = Modifier.fillMaxWidth())
                if ("user" in info.fields) OutlinedTextField(c.user, { c = c.copy(user = it.trim()) }, singleLine = true, label = { Text("Benutzername") }, modifier = Modifier.fillMaxWidth())
                if ("secret" in info.fields) OutlinedTextField(c.secret, { c = c.copy(secret = it) }, singleLine = true,
                    label = { Text(if (info.type == "jamendo") "Client-ID" else "Passwort") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                if ("collection" in info.fields) OutlinedTextField(c.collection, { c = c.copy(collection = it.trim()) }, singleLine = true,
                    label = { Text("Sammlung (optional)") }, modifier = Modifier.fillMaxWidth())
                Text("Zugangsdaten werden verschlüsselt auf dem Gerät gespeichert.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(c) }, enabled = c.name.isNotBlank() && ("url" !in info.fields || c.url.isNotBlank())) { Text("Speichern & testen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun WebDavEditor(initial: ServerSettings.WebDav?, onDismiss: () -> Unit, onSave: (ServerSettings.WebDav) -> Unit) {
    var url by remember { mutableStateOf(initial?.url ?: "https://") }
    var user by remember { mutableStateOf(initial?.user ?: "") }
    var pass by remember { mutableStateOf(initial?.password ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Musik-Ordner auf dem NAS") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it.trim() }, singleLine = true, label = { Text("WebDAV-Adresse des Musik-Ordners") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(user, { user = it.trim() }, singleLine = true, label = { Text("Benutzername") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pass, { pass = it }, singleLine = true, label = { Text("Passwort") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Text("Am besten ein eigener NAS-Benutzer, der nur in den Musik-Ordner schreiben darf.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(ServerSettings.WebDav(url, user, pass)) }, enabled = url.length > 10) { Text("Speichern & testen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Search results from external sources, appended under your own results in the library search. */
fun LazyListScope.externalResults(ui: ExternalSearchUi, hasWebDav: Boolean, vm: SourcesViewModel, player: PlayerViewModel) {
    if (ui.results.isEmpty() && !ui.busy) return
    item {
        Row(Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Aus deinen Quellen", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        MessageBar(vm)
    }
    ui.results.forEach { r ->
        if (r.error != null) item(key = "err-${r.config.id}") {
            Text("${r.config.name}: ${r.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        items(r.tracks, key = { "x-${it.sourceId}-${it.id}" }) { t ->
            var menu by remember { mutableStateOf(false) }
            val uri = LocalUriHandler.current
            Row(Modifier.fillMaxWidth().clickable { vm.play(t, player) }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(t.artworkUrl, Modifier.size(48.dp), size = 128)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(t.artist, t.sourceName, t.license.label.takeIf { t.license.allowsPersonalCopy }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(AppIcons.More, "Optionen") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Abspielen") }, onClick = { menu = false; vm.play(t, player) })
                        if (t.importable || t.needsResolve) DropdownMenuItem(
                            text = { Text(if (hasWebDav) "Zu meiner Bibliothek hinzufügen" else "Zur Bibliothek (erst NAS-Ordner einrichten)") },
                            enabled = hasWebDav, onClick = { menu = false; vm.import(t) },
                        )
                        t.pageUrl?.let { p -> DropdownMenuItem(text = { Text("Quelle & Lizenz ansehen") }, onClick = { menu = false; uri.openUri(p) }) }
                    }
                }
            }
        }
    }
}
