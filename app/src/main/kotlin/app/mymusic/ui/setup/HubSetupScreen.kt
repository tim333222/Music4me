package app.mymusic.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.mymusic.MyMusicApp
import app.mymusic.data.settings.ServerSettings
import app.mymusic.data.sync.SyncWorker
import kotlinx.coroutines.launch

/** First start (and after "alles löschen"): connect to the MyMusic Hub on your NAS — the app's only music server. */
@Composable
fun HubSetupScreen() {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as MyMusicApp).container }
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Mit deinem MyMusic Hub verbinden", style = MaterialTheme.typography.headlineSmall)
        Text("Die IP-Adresse deines NAS und den Kopplungsschlüssel aus dem Protokoll des Hub-Containers eintragen. Dein Handy muss im selben WLAN sein.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("NAS-Adresse, z. B. 192.168.1.20") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it }, singleLine = true, label = { Text("Kopplungsschlüssel") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Button(enabled = !busy && url.isNotBlank() && key.trim().length >= 16, onClick = {
            busy = true; result = null
            scope.launch {
                val clean = url.trim().trimEnd('/').let { if (it.contains("://")) it else "http://$it" }.let { if (Regex(":\\d+$").containsMatchIn(it)) it else "$it:8723" }
                val h = ServerSettings.Hub(clean, key.trim())
                val test = container.hubSync.test(h)
                if (test.startsWith("Hub erreichbar")) {
                    container.settings.saveHub(h) // the app switches to the library as soon as this is saved
                    app.mymusic.sync.HubSyncWorker.schedule(context)
                    SyncWorker.start(context)
                }
                result = test; busy = false
            }
        }) { Text("Verbinden") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        result?.let { Text(it, color = if (it.startsWith("Hub erreichbar")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
    }
}
