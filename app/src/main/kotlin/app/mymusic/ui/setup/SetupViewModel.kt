package app.mymusic.ui.setup

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mymusic.core.subsonic.Credentials
import app.mymusic.core.subsonic.EndpointPolicy
import app.mymusic.core.subsonic.EndpointResult
import app.mymusic.core.subsonic.ServerCapabilities
import app.mymusic.core.subsonic.ServerEndpoint
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import app.mymusic.MyMusicApp
import app.mymusic.data.settings.ServerConfig
import app.mymusic.data.sync.SyncWorker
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
    /** The user confirmed unencrypted HTTP for the current address. */
    val allowHttp: Boolean = false,
    /** Show the "connect without encryption?" question; [httpHostIsLocal] picks the wording. */
    val askHttpConsent: Boolean = false,
    val httpHostIsLocal: Boolean = true,
    val pendingCertificate: TlsTrust.CertInfo? = null,
    val trustedFingerprint: String? = null,
    val busy: Boolean = false,
    val notice: String? = null,
    val result: List<String>? = null,
    val error: String? = null,
    val errorDetails: String? = null,
    val canSave: Boolean = false,
    val prefilledFromBackup: Boolean = false,
) {
    val canTest: Boolean get() = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
}

class SetupViewModel(private val app: Application) : AndroidViewModel(app) {
    /** The configuration of the last successful test — the only one that can be saved. */
    private var lastGood: ServerConfig? = null

    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state.asStateFlow()

    init {
        // Editing: start from the saved server. After restoring a backup: offer its address and user name.
        viewModelScope.launch {
            val settings = (app as MyMusicApp).container.settings
            val current = settings.current()
            val prefs = settings.currentPrefs()
            if (current != null) {
                _state.update { it.copy(url = current.baseUrl, username = current.username, password = current.password,
                    allowHttp = current.insecureHttp, trustedFingerprint = current.trustedFingerprint) }
            } else if (prefs.pendingServerUrl != null) {
                _state.update { it.copy(url = prefs.pendingServerUrl, username = prefs.pendingServerUser ?: "", prefilledFromBackup = true,
                    notice = "Aus deiner Sicherung übernommen – bitte nur noch das Passwort eingeben.") }
            }
        }
    }

    fun save(onDone: () -> Unit = {}) {
        val config = lastGood ?: return
        viewModelScope.launch {
            val container = (app as MyMusicApp).container
            val previous = container.settings.current()
            // A different server means a different library: drop the old catalogue (your history and settings stay).
            if (previous != null && previous.baseUrl != config.baseUrl) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val db = container.db.openHelper.writableDatabase
                    listOf("track", "album", "server_artist", "artist", "artist_name", "track_artist", "album_artist", "artist_suggestion", "playlist", "playlist_entry")
                        .forEach { db.execSQL("DELETE FROM `$it`") }
                }
                runCatching { container.offline.removeAll() }
                container.settings.clearSyncState()
                container.brain.catalogChanged()
            }
            container.settings.save(config)
            container.settings.updatePrefs { it.copy(pendingServerUrl = null, pendingServerUser = null) }
            SyncWorker.start(app)
            _state.update { it.copy(canSave = false) }
            onDone()
        }
    }

    fun onUrl(v: String) = _state.update {
        it.copy(canSave = false, url = v, allowHttp = false, result = null, error = null, errorDetails = null, notice = null,
            pendingCertificate = null, trustedFingerprint = null)
    }
    fun onUsername(v: String) = _state.update { it.copy(canSave = false, username = v, result = null, error = null, errorDetails = null) }
    fun onPassword(v: String) = _state.update { it.copy(canSave = false, password = v, result = null, error = null, errorDetails = null) }

    fun confirmHttp() {
        _state.update { it.copy(allowHttp = true, askHttpConsent = false) }
        testConnection()
    }
    fun dismissHttp() = _state.update { it.copy(askHttpConsent = false) }

    fun trustPendingCertificate() {
        val cert = _state.value.pendingCertificate ?: return
        _state.update { it.copy(trustedFingerprint = cert.fingerprint, pendingCertificate = null, error = null, errorDetails = null) }
        testConnection()
    }

    fun testConnection() = attempt(redirectsLeft = 2)

    private fun attempt(redirectsLeft: Int) {
        val s = _state.value
        if (s.url.isBlank() || s.username.isBlank() || s.password.isEmpty()) return
        when (val ep = EndpointPolicy.parse(s.url, s.allowHttp)) {
            is EndpointResult.Invalid -> _state.update { it.copy(busy = false, error = ep.message, errorDetails = null) }
            is EndpointResult.NeedsHttpConfirmation -> _state.update { it.copy(busy = false, askHttpConsent = true, httpHostIsLocal = ep.isLocal) }
            is EndpointResult.Ok -> {
                _state.update { it.copy(busy = true, error = null, errorDetails = null, result = null) }
                viewModelScope.launch { run(ep.endpoint, s, redirectsLeft, legacyAuth = false) }
            }
        }
    }

    private suspend fun run(endpoint: ServerEndpoint, s: SetupUiState, redirectsLeft: Int, legacyAuth: Boolean) {
        val http = s.trustedFingerprint?.let { TlsTrust.clientTrusting(it, SubsonicClient.defaultHttp) } ?: SubsonicClient.defaultHttp
        try {
            val creds = Credentials.Password(s.username.trim(), s.password)
            val caps = SubsonicClient(SubsonicRequestBuilder(endpoint, creds, legacyPasswordAuth = legacyAuth), http).probe()
            lastGood = ServerConfig(endpoint.baseUrl, s.username.trim(), s.password, endpoint.isInsecureHttp, s.trustedFingerprint, legacyAuth)
            _state.update { it.copy(busy = false, canSave = true, result = describe(caps, endpoint, s.trustedFingerprint != null, legacyAuth)) }
        } catch (e: SubsonicException) {
            when (e.kind) {
                SubsonicException.Kind.TOKEN_AUTH_UNSUPPORTED ->
                    if (!legacyAuth) run(endpoint, s, redirectsLeft, legacyAuth = true) else fail(e)
                SubsonicException.Kind.REDIRECT -> {
                    val target = e.redirectBase
                    if (redirectsLeft > 0 && target != null && SubsonicClient.isUsableBase(target) && target != endpoint.baseUrl) {
                        // Take over the server's real address. A switch to https never needs HTTP consent.
                        val sameHost = EndpointPolicy.hostOf(target) == EndpointPolicy.hostOf(endpoint.baseUrl)
                        _state.update { it.copy(url = target, allowHttp = it.allowHttp && sameHost, notice = "Dein Server leitet auf $target um. Ich habe diese Adresse übernommen.") }
                        attempt(redirectsLeft - 1)
                    } else fail(e)
                }
                SubsonicException.Kind.PLAINTEXT_SERVER -> {
                    val newUrl = "http://" + s.url.trim().replaceFirst(Regex("^[a-zA-Z]+://"), "")
                    _state.update { it.copy(url = newUrl, allowHttp = false, notice = "Dein Server spricht nur unverschlüsseltes HTTP. Ich habe die Adresse auf http:// umgestellt.") }
                    attempt(redirectsLeft) // asks for HTTP consent next
                }
                SubsonicException.Kind.UNTRUSTED_CERTIFICATE -> offerCertificate(endpoint.baseUrl, e)
                SubsonicException.Kind.OTHER -> fail(e)
            }
        }
    }

    private fun fail(e: SubsonicException) = _state.update { it.copy(busy = false, error = e.message, errorDetails = e.details) }

    private suspend fun offerCertificate(baseUrl: String, e: SubsonicException) {
        val uri = URI(baseUrl)
        try {
            val cert = TlsTrust.fetchCertificate(uri.host, if (uri.port > 0) uri.port else 443)
            _state.update { it.copy(busy = false, pendingCertificate = cert, error = e.message, errorDetails = e.details) }
        } catch (x: Exception) {
            _state.update { it.copy(busy = false, error = "${e.message} Das Zertifikat konnte nicht gelesen werden.", errorDetails = "${x.javaClass.simpleName}: ${x.message.orEmpty()}") }
        }
    }

    private fun describe(c: ServerCapabilities, ep: ServerEndpoint, pinned: Boolean, legacyAuth: Boolean): List<String> = buildList {
        add("Verbunden ✓")
        add("Adresse: ${ep.baseUrl}")
        add("Server: ${c.serverType ?: "Subsonic-kompatibel"} · API ${c.apiVersion}")
        add("OpenSubsonic: ${if (c.openSubsonic) "ja" else "nein"}")
        add("Mehrere Künstler pro Titel vom Server: ${if (c.multiArtists) "ja" else "nein – die App erkennt sie selbst"}")
        add("Synchronisierte Songtexte (songLyrics): ${if (c.songLyrics) "ja" else "nein"}")
        add("Bibliothek nach Alben/Künstlern (ID3): ${if (c.id3Browsing) "ja" else "nein"}")
        if (ep.isInsecureHttp) add("Verbindung: unverschlüsselt (HTTP), von dir bestätigt")
        if (pinned) add("Verbindung: verschlüsselt mit dem von dir bestätigten Zertifikat")
        if (legacyAuth) add("Anmeldung: Passwort-Verfahren, weil der Server keine Token-Anmeldung unterstützt")
    }
}
