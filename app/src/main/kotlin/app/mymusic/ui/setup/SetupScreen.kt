package app.mymusic.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun SetupScreen(vm: SetupViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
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
                Text("Mit deinem Musikserver verbinden", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Navidrome, OpenSubsonic, Airsonic oder Subsonic. Dein Passwort wird nie direkt gesendet.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = s.url, onValueChange = vm::onUrl, singleLine = true,
                    label = { Text("Serveradresse") }, placeholder = { Text("musik.example.com") },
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
                if (s.showHttpOption) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = s.allowHttpOnLan, onCheckedChange = vm::onAllowHttp)
                        Text("Unverschlüsseltes HTTP für diesen Server im Heimnetz erlauben", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Button(onClick = vm::testConnection, enabled = s.canTest, modifier = Modifier.fillMaxWidth()) {
                    if (s.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Verbindung testen")
                }
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                s.result?.let { lines ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            lines.forEachIndexed { i, line ->
                                Text(line, style = if (i == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
