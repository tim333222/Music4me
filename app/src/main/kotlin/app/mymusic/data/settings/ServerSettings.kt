package app.mymusic.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ServerConfig(
    val baseUrl: String,
    val username: String,
    val password: String,
    val insecureHttp: Boolean,
    val trustedFingerprint: String?,
    val legacyPasswordAuth: Boolean,
)

/** Everything the user can configure (besides the server). Defaults are the sensible choice for most people. */
data class AppPrefs(
    val themeMode: String = "system",          // system | light | dark
    val dynamicColor: Boolean = false,          // Material You colours from the wallpaper (Android 12+)
    val streamQualityWifi: String = "original", // original | 320 | 256 | 192 | 128 | 96
    val streamQualityMobile: String = "original",
    val downloadQuality: String = "original",
    val autoSyncHours: Int = 24,                // 0 = off
    val scrobble: Boolean = true,
    val useHistory: Boolean = true,
    val lyricsLarge: Boolean = false,
    val showReasons: Boolean = true,
    val autoBackup: String = "off",             // off | daily | weekly
    val autoBackupFolder: String? = null,       // persisted SAF tree URI
    val lastBackupAtMs: Long = 0,
    val lastBackupError: String? = null,
    /** Server address/user from a restored backup, offered on the setup screen. */
    val pendingServerUrl: String? = null,
    val pendingServerUser: String? = null,
    /** Fetch lyrics from LRCLIB when the server has none (sends artist, title, album, duration). */
    val onlineLyrics: Boolean = true,
    /** LRCLIB server: the public one, or your own instance (LRCLIB is open source, e.g. via Docker on a NAS). */
    val lyricsServer: String = "https://lrclib.net",
    /** Optional language model for the DJ (off by default; only used after the user enables it). */
    val aiEnabled: Boolean = false,
    val aiKind: String = "anthropic",            // anthropic | openai
    val aiBaseUrl: String = "https://api.anthropic.com",
    val aiModel: String = "claude-haiku-5-5",
    /** "Weekly Top Hits" + "Long Time No Hear" on the server, refreshed weekly. */
    val weeklyPlaylists: Boolean = true,
    val weeklyTopId: String? = null,
    val weeklyLtnhId: String? = null,
    val weeklyUpdatedAtMs: Long = 0,
    /** Last searches, newest first (one per line). */
    val recentSearches: String = "",
    /** Last state of the MusicBrainz check, shown on its page. */
    val mbStatus: String = "",
    /** The user started the check once: keep new albums and artists checked weekly. */
    val mbAuto: Boolean = false,
    /** The "So geht's" tips on the home screen were dismissed. */
    val tipsSeen: Boolean = false,
    val mbMatcherVersion: Int = 1,
    val coverAuditAtMs: Long = 0,
    val mbGroupCoversDone: Boolean = false,
    /** Use the on-device model for the DJ when it is installed. */
    val aiLocal: Boolean = true,
    /** Sure, complete album corrections are applied by themselves while the collection check runs. */
    val mbAutoApply: Boolean = true,
    /** A DJ mix doesn't just end: fitting songs keep coming (like Autoplay in Apple Music). */
    val endlessDj: Boolean = true,
    /** Songs at the same loudness (ReplayGain from the files). */
    val evenLoudness: Boolean = true,
    /** Soft fades between songs in DJ mixes (albums stay untouched). */
    val djTransitions: Boolean = true,
)

data class SyncSummary(
    val lastSyncAtMs: Long,
    val tracks: Int,
    val changed: Int,
    val missing: Int,
    val artists: Int,
    val suggestions: Int,
)

private val Context.settings by preferencesDataStore(name = "settings")

/**
 * Server settings in DataStore. The password is AES-GCM encrypted with a key that lives in the
 * Android Keystore and never leaves the device; the plain password is never written to disk or logs.
 */
class ServerSettings(private val context: Context) {
    private object K {
        val url = stringPreferencesKey("server_url")
        val user = stringPreferencesKey("server_user")
        val secret = stringPreferencesKey("server_secret")
        val http = booleanPreferencesKey("server_http")
        val pin = stringPreferencesKey("server_cert_pin")
        val legacy = booleanPreferencesKey("server_legacy_auth")
        val syncAt = longPreferencesKey("sync_at")
        val syncTracks = intPreferencesKey("sync_tracks")
        val syncChanged = intPreferencesKey("sync_changed")
        val syncMissing = intPreferencesKey("sync_missing")
        val syncArtists = intPreferencesKey("sync_artists")
        val syncSuggestions = intPreferencesKey("sync_suggestions")
        val wifiOnly = booleanPreferencesKey("downloads_wifi_only")
        val derivedVersion = intPreferencesKey("derived_version")
        val theme = stringPreferencesKey("p_theme")
        val dynamic = booleanPreferencesKey("p_dynamic")
        val qWifi = stringPreferencesKey("p_q_wifi")
        val qMobile = stringPreferencesKey("p_q_mobile")
        val qDownload = stringPreferencesKey("p_q_download")
        val autoSync = intPreferencesKey("p_auto_sync_h")
        val scrobble = booleanPreferencesKey("p_scrobble")
        val useHistory = booleanPreferencesKey("p_use_history")
        val lyricsLarge = booleanPreferencesKey("p_lyrics_large")
        val showReasons = booleanPreferencesKey("p_show_reasons")
        val autoBackup = stringPreferencesKey("p_auto_backup")
        val autoBackupFolder = stringPreferencesKey("p_auto_backup_folder")
        val lastBackup = longPreferencesKey("p_last_backup")
        val lastBackupError = stringPreferencesKey("p_last_backup_error")
        val pendingUrl = stringPreferencesKey("p_pending_url")
        val pendingUser = stringPreferencesKey("p_pending_user")
        val onlineLyrics = booleanPreferencesKey("p_online_lyrics")
        val lyricsServer = stringPreferencesKey("p_lyrics_server")
        val aiEnabled = booleanPreferencesKey("p_ai_enabled")
        val aiKind = stringPreferencesKey("p_ai_kind")
        val aiBaseUrl = stringPreferencesKey("p_ai_base")
        val aiModel = stringPreferencesKey("p_ai_model")
        val aiSecret = stringPreferencesKey("p_ai_secret")
        val weekly = booleanPreferencesKey("p_weekly")
        val weeklyTop = stringPreferencesKey("p_weekly_top")
        val weeklyLtnh = stringPreferencesKey("p_weekly_ltnh")
        val weeklyAt = longPreferencesKey("p_weekly_at")
        val recentSearches = stringPreferencesKey("p_recent_searches")
        val mbStatus = stringPreferencesKey("p_mb_status")
        val mbAuto = booleanPreferencesKey("p_mb_auto")
        val tipsSeen = booleanPreferencesKey("p_tips_seen")
        val mbMatcher = intPreferencesKey("p_mb_matcher")
        val coverAudit = longPreferencesKey("p_cover_audit")
        val groupCovers = booleanPreferencesKey("p_group_covers")
        val mbAutoApply = booleanPreferencesKey("p_mb_auto_apply")
        val endlessDj = booleanPreferencesKey("p_endless_dj")
        val evenLoudness = booleanPreferencesKey("p_even_loudness")
        val djTransitions = booleanPreferencesKey("p_dj_transitions")
        val aiLocal = booleanPreferencesKey("p_ai_local")
        val sources = stringPreferencesKey("p_sources")
        val davUrl = stringPreferencesKey("p_dav_url")
        val davUser = stringPreferencesKey("p_dav_user")
        val davSecret = stringPreferencesKey("p_dav_secret")
    }

    val prefs: Flow<AppPrefs> = context.settings.data.map { p ->
        val d = AppPrefs()
        AppPrefs(
            themeMode = p[K.theme] ?: d.themeMode, dynamicColor = p[K.dynamic] ?: d.dynamicColor,
            streamQualityWifi = p[K.qWifi] ?: d.streamQualityWifi, streamQualityMobile = p[K.qMobile] ?: d.streamQualityMobile,
            downloadQuality = p[K.qDownload] ?: d.downloadQuality, autoSyncHours = p[K.autoSync] ?: d.autoSyncHours,
            scrobble = p[K.scrobble] ?: d.scrobble, useHistory = p[K.useHistory] ?: d.useHistory,
            lyricsLarge = p[K.lyricsLarge] ?: d.lyricsLarge, showReasons = p[K.showReasons] ?: d.showReasons,
            autoBackup = p[K.autoBackup] ?: d.autoBackup, autoBackupFolder = p[K.autoBackupFolder],
            lastBackupAtMs = p[K.lastBackup] ?: 0, lastBackupError = p[K.lastBackupError],
            pendingServerUrl = p[K.pendingUrl], pendingServerUser = p[K.pendingUser],
            onlineLyrics = p[K.onlineLyrics] ?: d.onlineLyrics,
            lyricsServer = p[K.lyricsServer] ?: d.lyricsServer,
            aiEnabled = p[K.aiEnabled] ?: d.aiEnabled, aiKind = p[K.aiKind] ?: d.aiKind,
            aiBaseUrl = p[K.aiBaseUrl] ?: d.aiBaseUrl, aiModel = p[K.aiModel] ?: d.aiModel,
            weeklyPlaylists = p[K.weekly] ?: d.weeklyPlaylists, weeklyTopId = p[K.weeklyTop], weeklyLtnhId = p[K.weeklyLtnh], weeklyUpdatedAtMs = p[K.weeklyAt] ?: 0,
            recentSearches = p[K.recentSearches] ?: "",
            mbStatus = p[K.mbStatus] ?: "", mbAuto = p[K.mbAuto] ?: false, tipsSeen = p[K.tipsSeen] ?: false,
            mbMatcherVersion = p[K.mbMatcher] ?: 1,
            coverAuditAtMs = p[K.coverAudit] ?: 0, mbGroupCoversDone = p[K.groupCovers] ?: false, mbAutoApply = p[K.mbAutoApply] ?: true, endlessDj = p[K.endlessDj] ?: true, evenLoudness = p[K.evenLoudness] ?: true, djTransitions = p[K.djTransitions] ?: true,
            aiLocal = p[K.aiLocal] ?: true,
        )
    }

    suspend fun currentPrefs(): AppPrefs = prefs.first()

    suspend fun updatePrefs(change: (AppPrefs) -> AppPrefs) {
        context.settings.edit { p ->
            val d = AppPrefs()
            val cur = AppPrefs(
                p[K.theme] ?: d.themeMode, p[K.dynamic] ?: d.dynamicColor, p[K.qWifi] ?: d.streamQualityWifi, p[K.qMobile] ?: d.streamQualityMobile,
                p[K.qDownload] ?: d.downloadQuality, p[K.autoSync] ?: d.autoSyncHours, p[K.scrobble] ?: d.scrobble, p[K.useHistory] ?: d.useHistory,
                p[K.lyricsLarge] ?: d.lyricsLarge, p[K.showReasons] ?: d.showReasons, p[K.autoBackup] ?: d.autoBackup, p[K.autoBackupFolder],
                p[K.lastBackup] ?: 0, p[K.lastBackupError], p[K.pendingUrl], p[K.pendingUser],
                p[K.onlineLyrics] ?: d.onlineLyrics, p[K.lyricsServer] ?: d.lyricsServer,
                p[K.aiEnabled] ?: d.aiEnabled, p[K.aiKind] ?: d.aiKind, p[K.aiBaseUrl] ?: d.aiBaseUrl, p[K.aiModel] ?: d.aiModel,
                p[K.weekly] ?: d.weeklyPlaylists, p[K.weeklyTop], p[K.weeklyLtnh], p[K.weeklyAt] ?: 0,
                p[K.recentSearches] ?: "", p[K.mbStatus] ?: "", p[K.mbAuto] ?: false, p[K.tipsSeen] ?: false, p[K.mbMatcher] ?: 1, p[K.coverAudit] ?: 0, p[K.groupCovers] ?: false, p[K.aiLocal] ?: true,
                p[K.mbAutoApply] ?: true, p[K.endlessDj] ?: true, p[K.evenLoudness] ?: true, p[K.djTransitions] ?: true,
            )
            val n = change(cur)
            p[K.theme] = n.themeMode; p[K.dynamic] = n.dynamicColor; p[K.qWifi] = n.streamQualityWifi; p[K.qMobile] = n.streamQualityMobile
            p[K.qDownload] = n.downloadQuality; p[K.autoSync] = n.autoSyncHours; p[K.scrobble] = n.scrobble; p[K.useHistory] = n.useHistory
            p[K.lyricsLarge] = n.lyricsLarge; p[K.showReasons] = n.showReasons; p[K.autoBackup] = n.autoBackup
            if (n.autoBackupFolder != null) p[K.autoBackupFolder] = n.autoBackupFolder else p.remove(K.autoBackupFolder)
            p[K.lastBackup] = n.lastBackupAtMs
            if (n.lastBackupError != null) p[K.lastBackupError] = n.lastBackupError else p.remove(K.lastBackupError)
            if (n.pendingServerUrl != null) p[K.pendingUrl] = n.pendingServerUrl else p.remove(K.pendingUrl)
            if (n.pendingServerUser != null) p[K.pendingUser] = n.pendingServerUser else p.remove(K.pendingUser)
            p[K.onlineLyrics] = n.onlineLyrics
            p[K.lyricsServer] = n.lyricsServer
            p[K.aiEnabled] = n.aiEnabled; p[K.aiKind] = n.aiKind; p[K.aiBaseUrl] = n.aiBaseUrl; p[K.aiModel] = n.aiModel
            p[K.weekly] = n.weeklyPlaylists; p[K.weeklyAt] = n.weeklyUpdatedAtMs
            p[K.recentSearches] = n.recentSearches
            p[K.mbStatus] = n.mbStatus; p[K.mbAuto] = n.mbAuto; p[K.tipsSeen] = n.tipsSeen; p[K.mbMatcher] = n.mbMatcherVersion
            p[K.coverAudit] = n.coverAuditAtMs; p[K.groupCovers] = n.mbGroupCoversDone; p[K.mbAutoApply] = n.mbAutoApply; p[K.endlessDj] = n.endlessDj; p[K.evenLoudness] = n.evenLoudness; p[K.djTransitions] = n.djTransitions; p[K.aiLocal] = n.aiLocal
            if (n.weeklyTopId != null) p[K.weeklyTop] = n.weeklyTopId else p.remove(K.weeklyTop)
            if (n.weeklyLtnhId != null) p[K.weeklyLtnh] = n.weeklyLtnhId else p.remove(K.weeklyLtnh)
        }
    }

    /** API key for the optional language model — encrypted with the Android Keystore like the server password. */
    val aiKey: Flow<String?> = context.settings.data.map { p -> p[K.aiSecret]?.let { runCatching { Crypto.decrypt(it) }.getOrNull() } }

    suspend fun saveAiKey(key: String?) {
        val secret = key?.trim()?.takeIf { it.isNotEmpty() }?.let { Crypto.encrypt(it) }
        context.settings.edit { p -> if (secret != null) p[K.aiSecret] = secret else p.remove(K.aiSecret) }
    }

    /** Music sources (JSON; secrets inside are sealed with [seal]). */
    val sourcesJson: Flow<String> = context.settings.data.map { it[K.sources] ?: "[]" }
    suspend fun saveSourcesJson(json: String) { context.settings.edit { it[K.sources] = json } }

    /** Encrypts a secret with the Android Keystore key (never leaves the device in plain text). */
    fun seal(plain: String): String = Crypto.encrypt(plain)
    fun unseal(stored: String): String? = runCatching { Crypto.decrypt(stored) }.getOrNull()

    /** WebDAV folder on your NAS where imports are stored. */
    /** The MyMusic Hub on the NAS: address and pairing key (encrypted). */
    data class Hub(val url: String, val key: String)

    val hub: Flow<Hub?> = context.settings.data.map { p ->
        val url = p[stringPreferencesKey("hub_url")] ?: return@map null
        Hub(url, p[stringPreferencesKey("hub_key")]?.let { runCatching { Crypto.decrypt(it) }.getOrNull() }.orEmpty())
    }

    suspend fun saveHub(h: Hub?) = context.settings.edit { p ->
        if (h == null) { p.remove(stringPreferencesKey("hub_url")); p.remove(stringPreferencesKey("hub_key")) }
        else { p[stringPreferencesKey("hub_url")] = h.url.trim().trimEnd('/'); p[stringPreferencesKey("hub_key")] = Crypto.encrypt(h.key.trim()) }
    }

    data class WebDav(val url: String, val user: String, val password: String)

    val webDav: Flow<WebDav?> = context.settings.data.map { p ->
        val url = p[K.davUrl] ?: return@map null
        WebDav(url, p[K.davUser].orEmpty(), p[K.davSecret]?.let { runCatching { Crypto.decrypt(it) }.getOrNull() }.orEmpty())
    }

    suspend fun saveWebDav(d: WebDav?) {
        context.settings.edit { p ->
            if (d == null) { p.remove(K.davUrl); p.remove(K.davUser); p.remove(K.davSecret); return@edit }
            p[K.davUrl] = d.url; p[K.davUser] = d.user; p[K.davSecret] = Crypto.encrypt(d.password)
        }
    }

    /** Clears the last sync summary (used when the server is removed). */
    suspend fun clearSyncState() {
        context.settings.edit { p -> listOf(K.syncAt, K.syncTracks, K.syncChanged, K.syncMissing, K.syncArtists, K.syncSuggestions).forEach { p.remove(it) }; p.remove(K.derivedVersion) }
    }

    suspend fun derivedVersion(): Int = context.settings.data.first()[K.derivedVersion] ?: 0
    suspend fun setDerivedVersion(v: Int) { context.settings.edit { it[K.derivedVersion] = v } }

    /** Offline downloads only over Wi-Fi/unmetered networks (default: yes). */
    val wifiOnlyDownloads: Flow<Boolean> = context.settings.data.map { it[K.wifiOnly] ?: true }

    suspend fun setWifiOnlyDownloads(v: Boolean) {
        context.settings.edit { it[K.wifiOnly] = v }
    }

    val config: Flow<ServerConfig?> = context.settings.data.map(::readConfig)
    suspend fun current(): ServerConfig? = config.first()

    private fun readConfig(p: Preferences): ServerConfig? {
        val url = p[K.url] ?: return null
        val user = p[K.user] ?: return null
        val secret = p[K.secret] ?: return null
        val password = runCatching { Crypto.decrypt(secret) }.getOrNull() ?: return null
        return ServerConfig(url, user, password, p[K.http] ?: false, p[K.pin], p[K.legacy] ?: false)
    }

    suspend fun save(c: ServerConfig) {
        val secret = Crypto.encrypt(c.password)
        context.settings.edit { p ->
            p[K.url] = c.baseUrl
            p[K.user] = c.username
            p[K.secret] = secret
            p[K.http] = c.insecureHttp
            if (c.trustedFingerprint != null) p[K.pin] = c.trustedFingerprint else p.remove(K.pin)
            p[K.legacy] = c.legacyPasswordAuth
        }
    }

    /** Removes the server and its credentials (library data is cleared separately). */
    suspend fun forgetServer() {
        context.settings.edit { p -> listOf(K.url, K.user, K.secret, K.http, K.pin, K.legacy).forEach { p.remove(it) } }
    }

    val lastSync: Flow<SyncSummary?> = context.settings.data.map { p ->
        p[K.syncAt]?.let { SyncSummary(it, p[K.syncTracks] ?: 0, p[K.syncChanged] ?: 0, p[K.syncMissing] ?: 0, p[K.syncArtists] ?: 0, p[K.syncSuggestions] ?: 0) }
    }

    suspend fun saveSync(s: SyncSummary) {
        context.settings.edit { p ->
            p[K.syncAt] = s.lastSyncAtMs; p[K.syncTracks] = s.tracks; p[K.syncChanged] = s.changed
            p[K.syncMissing] = s.missing; p[K.syncArtists] = s.artists; p[K.syncSuggestions] = s.suggestions
        }
    }
}

private object Crypto {
    private const val ALIAS = "mymusic_server_credentials"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String {
        val (iv, ct) = stored.split(':', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(c.doFinal(ct), Charsets.UTF_8)
    }
}
