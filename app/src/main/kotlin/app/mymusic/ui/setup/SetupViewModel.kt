package app.mymusic.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mymusic.core.subsonic.Credentials
import app.mymusic.core.subsonic.EndpointPolicy
import app.mymusic.core.subsonic.EndpointResult
import app.mymusic.core.subsonic.ServerCapabilities
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import app.mymusic.subsonic.SubsonicClient
import app.mymusic.subsonic.SubsonicException
import app.mymusic.subsonic.TlsTrust
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI

data class SetupUiState(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    /** Shown as soon as the address starts with http:// (or after the server turned out to speak HTTP only). */
    val showHttpOption: Boolean = false,
    val httpHostIsLocal: Boolean = true,
    val allowHttp: Boolean = false,
    /** A certificate Android doesn't trust, waiting for the user's decision. */
    val pendingCertificate: TlsTrust.CertInfo? = null,
    val trustedFingerprint: String? = null,
    val busy: Boolean = false,
    val notice: String? = null,
    val result: List<String>? = null,
    val error: String? = null,
) {
    val canTest: Boolean get() = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
}

class SetupViewModel : ViewModel() {
    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state.asStateFlow()

    fun onUrl(v: String) = _state.update {
        val http = EndpointPolicy.isHttpRequested(v)
        it.copy(
            url = v, result = null, error = null, notice = null, pendingCertificate = null, trustedFingerprint = null,
            showHttpOption = http, allowHttp = it.allowHttp && http,
            httpHostIsLocal = EndpointPolicy.hostOf(v)?.let(EndpointPolicy::isLocalHost) ?: true,
        )
    }
    fun onUsername(v: String) = _state.update { it.copy(username = v, result = null, error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, result = null, error = null) }
    fun onAllowHttp(v: Boolean) = _state.update { it.copy(allowHttp = v, error = null) }

    fun trustPendingCertificate() {
        val cert = _state.value.pendingCertificate ?: return
        _state.update { it.copy(trustedFingerprint = cert.fingerprint, pendingCertificate = null, error = null) }
        testConnection()
    }

    fun testConnection() {
        val s = _state.value
        if (!s.canTest) return
        when (val ep = EndpointPolicy.parse(s.url, s.allowHttp)) {
            is EndpointResult.Invalid -> _state.update { it.copy(error = ep.message) }
            is EndpointResult.NeedsHttpConfirmation -> _state.update {
                it.copy(showHttpOption = true, httpHostIsLocal = ep.isLocal, error = "Bitte bestätige unten, dass du unverschlüsseltes HTTP verwenden möchtest.")
            }
            is EndpointResult.Ok -> {
                _state.update { it.copy(busy = true, error = null, notice = null, result = null) }
                viewModelScope.launch {
                    val http = s.trustedFingerprint?.let { TlsTrust.clientTrusting(it, SubsonicClient.defaultHttp) } ?: SubsonicClient.defaultHttp
                    try {
                        val client = SubsonicClient(SubsonicRequestBuilder(ep.endpoint, Credentials.Password(s.username.trim(), s.password)), http)
                        val caps = client.probe()
                        _state.update { it.copy(busy = false, result = describe(caps, ep.endpoint.isInsecureHttp, s.trustedFingerprint != null)) }
                    } catch (e: SubsonicException) {
                        when (e.kind) {
                            SubsonicException.Kind.PLAINTEXT_SERVER -> switchToHttp(s.url)
                            SubsonicException.Kind.UNTRUSTED_CERTIFICATE -> offerCertificate(ep.endpoint.baseUrl, e.message)
                            SubsonicException.Kind.OTHER -> _state.update { it.copy(busy = false, error = e.message) }
                        }
                    }
                }
            }
        }
    }

    /** The server only speaks HTTP: rewrite the address and ask for the (required) confirmation. */
    private fun switchToHttp(current: String) {
        val withoutScheme = current.trim().replaceFirst(Regex("^[a-zA-Z]+://"), "")
        val newUrl = "http://$withoutScheme"
        _state.update {
            it.copy(
                busy = false, url = newUrl, showHttpOption = true, allowHttp = false,
                httpHostIsLocal = EndpointPolicy.hostOf(newUrl)?.let(EndpointPolicy::isLocalHost) ?: true,
                notice = "Dein Server spricht nur unverschlüsseltes HTTP. Ich habe die Adresse auf http:// umgestellt. Setze unten das Häkchen und tippe erneut auf „Verbindung testen“.",
            )
        }
    }

    private suspend fun offerCertificate(baseUrl: String, message: String?) {
        val uri = URI(baseUrl)
        try {
            val cert = TlsTrust.fetchCertificate(uri.host, if (uri.port > 0) uri.port else 443)
            _state.update { it.copy(busy = false, pendingCertificate = cert, error = message) }
        } catch (e: Exception) {
            _state.update { it.copy(busy = false, error = "$message Das Zertifikat konnte nicht gelesen werden: ${e.message ?: e.javaClass.simpleName}") }
        }
    }

    private fun describe(c: ServerCapabilities, insecure: Boolean, pinned: Boolean): List<String> = buildList {
        add("Verbunden ✓")
        add("Server: ${c.serverType ?: "Subsonic-kompatibel"} · API ${c.apiVersion}")
        add("OpenSubsonic: ${if (c.openSubsonic) "ja" else "nein"}")
        add("Mehrere Künstler pro Titel vom Server: ${if (c.multiArtists) "ja" else "nein – die App erkennt sie selbst"}")
        add("Synchronisierte Songtexte (songLyrics): ${if (c.songLyrics) "ja" else "nein"}")
        add("Bibliothek nach Alben/Künstlern (ID3): ${if (c.id3Browsing) "ja" else "nein"}")
        if (insecure) add("Verbindung: unverschlüsselt (HTTP), von dir bestätigt")
        if (pinned) add("Verbindung: verschlüsselt mit dem von dir bestätigten Zertifikat")
    }
}
