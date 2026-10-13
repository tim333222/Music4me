package app.mymusic.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun SetupScreen(onBack: (() -> Unit)? = null, vm: SetupViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    onBack?.let { androidx.activity.compose.BackHandler(onBack = it) }

    if (s.askHttpConsent) {
        AlertDialog(
            onDismissRequest = vm::dismissHttp,
            title = { Text("Unverschlüsselt verbinden?") },
            text = {
                Text(
                    if (s.httpHostIsLocal) "Die Verbindung zu deinem Server im Heimnetz wird nicht verschlüsselt. Das ist im eigenen Netz üblich."
                    else "Dein Server wird über das Internet ohne Verschlüsselung erreicht. Wer den Datenverkehr mitliest (etwa in öffentlichen WLANs), kann deine Anmeldedaten abfangen und damit auf deinen Server zugreifen."
                )
            },
            confirmButton = { TextButton(onClick = vm::confirmHttp) { Text("Ja, mit HTTP verbinden") } },
            dismissButton = { TextButton(onClick = vm::dismissHttp) { Text("Abbrechen") } },
        )
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Readable width on tablets; full width on compact screens such as the Titan 2 Elite.
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onBack != null) androidx.compose.material3.TextButton(onClick = onBack) { Text("← Zurück") }
                Text(if (onBack != null) "Zugangsdaten ändern" else "Mit deinem Musikserver verbinden", style = MaterialTheme.typography.headlineSmall)
                s.notice?.takeIf { s.prefilledFromBackup }?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
                Text("Navidrome, OpenSubsonic, Airsonic oder Subsonic. Beispiel: http://192.168.178.20:4533", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = s.url, onValueChange = vm::onUrl, singleLine = true,
                    label = { Text("Serveradresse") }, placeholder = { Text("http://192.168.178.20:4533") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = s.username, onValueChange = vm::onUsername, singleLine = true,
                    label = { Text("Benutzername") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = s.password, onValueChange = vm::onPassword, singleLine = true,
                    label = { Text("Passwort") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { vm.testConnection() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = vm::testConnection, enabled = s.canTest, modifier = Modifier.fillMaxWidth()) {
                    if (s.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Verbindung testen")
                }
                s.notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                s.errorDetails?.let {
                    SelectionContainer {
                        Text("Technische Details: $it", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                s.pendingCertificate?.let { cert ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (cert.selfSigned) "Selbstsigniertes Zertifikat" else "Unbekanntes Zertifikat", style = MaterialTheme.typography.titleMedium)
                            Text("Ausgestellt für: ${cert.subject}", style = MaterialTheme.typography.bodySmall)
                            if (!cert.selfSigned) Text("Aussteller: ${cert.issuer}", style = MaterialTheme.typography.bodySmall)
                            Text("Gültig bis: ${cert.validUntil}", style = MaterialTheme.typography.bodySmall)
                            Text("Fingerabdruck (SHA-256):", style = MaterialTheme.typography.bodySmall)
                            Text(cert.fingerprint, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            Text("Vertraue nur, wenn das wirklich dein Server ist. Danach akzeptiert die App genau dieses Zertifikat und lehnt jedes andere weiterhin ab.",
                                style = MaterialTheme.typography.bodySmall)
                            Button(onClick = vm::trustPendingCertificate, modifier = Modifier.fillMaxWidth()) { Text("Diesem Zertifikat vertrauen") }
                        }
                    }
                }
                s.result?.let { lines ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            lines.forEachIndexed { i, line ->
                                Text(line, style = if (i == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (s.canSave) {
                    Button(onClick = { vm.save { onBack?.invoke() } }, modifier = Modifier.fillMaxWidth()) { Text(if (onBack != null) "Speichern" else "Speichern & Bibliothek laden") }
                }
            }
        }
    }
}
