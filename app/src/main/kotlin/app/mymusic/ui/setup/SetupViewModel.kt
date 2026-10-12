package app.mymusic.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mymusic.core.subsonic.Credentials
import app.mymusic.core.subsonic.EndpointPolicy
import app.mymusic.core.subsonic.EndpointResult
import app.mymusic.core.subsonic.ServerCapabilities
import app.mymusic.subsonic.SubsonicClient
import app.mymusic.subsonic.SubsonicException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SetupUiState(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val allowHttpOnLan: Boolean = false,
    val showHttpOption: Boolean = false,
    val busy: Boolean = false,
    val result: List<String>? = null,
    val error: String? = null,
) {
    val canTest: Boolean get() = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
}

class SetupViewModel : ViewModel() {
    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state.asStateFlow()

    fun onUrl(v: String) = _state.update { it.copy(url = v, result = null, error = null) }
    fun onUsername(v: String) = _state.update { it.copy(username = v, result = null, error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, result = null, error = null) }
    fun onAllowHttp(v: Boolean) = _state.update { it.copy(allowHttpOnLan = v, error = null) }

    fun testConnection() {
        val s = _state.value
        if (!s.canTest) return
        when (val ep = EndpointPolicy.parse(s.url, s.allowHttpOnLan)) {
            is EndpointResult.Invalid -> _state.update { it.copy(error = ep.message) }
            is EndpointResult.NeedsHttpConfirmation -> _state.update {
                it.copy(showHttpOption = true, error = "\"${ep.host}\" ist im Heimnetz, aber die Adresse nutzt unverschlüsseltes HTTP. Bestätige das unten, wenn du dem Netz vertraust.")
            }
            is EndpointResult.Ok -> {
                _state.update { it.copy(busy = true, error = null, result = null) }
                viewModelScope.launch {
                    try {
                        val client = SubsonicClient(SubsonicRequestBuilderFactory.create(ep.endpoint, Credentials.Password(s.username.trim(), s.password)))
                        val caps = client.probe()
                        _state.update { it.copy(busy = false, result = describe(caps, ep.endpoint.isInsecureHttp)) }
                    } catch (e: SubsonicException) {
                        _state.update { it.copy(busy = false, error = e.message) }
                    }
                }
            }
        }
    }

    private fun describe(c: ServerCapabilities, insecure: Boolean): List<String> = buildList {
        add("Verbunden ✓")
        add("Server: ${c.serverType ?: "Subsonic-kompatibel"} · API ${c.apiVersion}")
        add("OpenSubsonic: ${if (c.openSubsonic) "ja" else "nein"}")
        add("Mehrere Künstler pro Titel vom Server: ${if (c.multiArtists) "ja" else "nein – die App erkennt sie selbst"}")
        add("Synchronisierte Songtexte (songLyrics): ${if (c.songLyrics) "ja" else "nein"}")
        add("Bibliothek nach Alben/Künstlern (ID3): ${if (c.id3Browsing) "ja" else "nein"}")
        if (insecure) add("Hinweis: Verbindung unverschlüsselt (nur im Heimnetz erlaubt)")
    }
}

/** Indirection so tests can replace request building later. */
object SubsonicRequestBuilderFactory {
    fun create(endpoint: app.mymusic.core.subsonic.ServerEndpoint, credentials: Credentials) =
        app.mymusic.core.subsonic.SubsonicRequestBuilder(endpoint, credentials)
}
