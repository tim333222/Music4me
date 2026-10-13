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
