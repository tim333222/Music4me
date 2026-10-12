package app.mymusic.core.subsonic

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/** Validated server address. HTTP is allowed only when explicitly accepted AND the host is local. */
data class ServerEndpoint(val baseUrl: String, val isInsecureHttp: Boolean)

sealed interface EndpointResult {
    data class Ok(val endpoint: ServerEndpoint) : EndpointResult
    data class Invalid(val message: String) : EndpointResult
    /**
     * Plain HTTP requested: allowed only after the user explicitly confirms it. [isLocal] decides how
     * strong the warning is (home network vs. internet, where credentials can be intercepted).
     */
    data class NeedsHttpConfirmation(val host: String, val isLocal: Boolean) : EndpointResult
}

object EndpointPolicy {
    /** True when the user typed http:// explicitly (the UI then offers the confirmation right away). */
    fun isHttpRequested(input: String): Boolean = input.trim().startsWith("http://", ignoreCase = true)

    fun hostOf(input: String): String? {
        var s = input.trim()
        if (!s.contains("://")) s = "https://$s"
        return runCatching { URI(s).host }.getOrNull()
    }

    fun parse(input: String, userAllowedHttp: Boolean): EndpointResult {
        var s = input.trim()
        if (s.isEmpty()) return EndpointResult.Invalid("Gib die Adresse deines Servers ein.")
        if (!s.contains("://")) s = "https://$s" // HTTPS by default
        val uri = runCatching { URI(s) }.getOrNull() ?: return EndpointResult.Invalid("Das sieht nicht wie eine gültige Adresse aus.")
        val scheme = uri.scheme?.lowercase()
        val host = uri.host ?: return EndpointResult.Invalid("In der Adresse fehlt der Servername.")
        if (scheme != "https" && scheme != "http") return EndpointResult.Invalid("Nur http:// und https:// werden unterstützt.")
        if (uri.userInfo != null) return EndpointResult.Invalid("Bitte keine Zugangsdaten in die Adresse schreiben, sondern in die Felder darunter.")
        val path = (uri.rawPath ?: "").trimEnd('/').removeSuffix("/rest")
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val base = "$scheme://$host$port$path"
        if (scheme == "http") {
            if (!userAllowedHttp) return EndpointResult.NeedsHttpConfirmation(host, isLocalHost(host))
            return EndpointResult.Ok(ServerEndpoint(base, isInsecureHttp = true))
        }
        return EndpointResult.Ok(ServerEndpoint(base, isInsecureHttp = false))
    }

    private val localSuffixes = listOf(".local", ".lan", ".home.arpa", ".internal", ".fritz.box", ".box", ".home", ".localdomain")

    fun isLocalHost(hostRaw: String): Boolean {
        val host = hostRaw.trim('[', ']').lowercase()
        if (host == "localhost" || localSuffixes.any { host.endsWith(it) }) return true
        if (!host.contains('.') && !host.contains(':')) return true // single-label LAN name, e.g. "nas"
        val v4 = host.split('.').mapNotNull { it.toIntOrNull() }
        if (v4.size == 4 && host.count { it == '.' } == 3 && v4.all { it in 0..255 }) return isPrivateIpv4(v4[0], v4[1])
        if (host.contains(':')) return host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")
        return false
    }

    /** For resolved addresses: the app checks the real IP behind a name such as "nas.example.com". */
    fun isPrivateAddress(bytes: ByteArray): Boolean = when (bytes.size) {
        4 -> isPrivateIpv4(bytes[0].toInt() and 0xff, bytes[1].toInt() and 0xff)
        16 -> (bytes[0].toInt() and 0xfe) == 0xfc || ((bytes[0].toInt() and 0xff) == 0xfe && (bytes[1].toInt() and 0xc0) == 0x80) ||
            bytes.take(15).all { it.toInt() == 0 } && bytes[15].toInt() == 1
        else -> false
    }

    private fun isPrivateIpv4(a: Int, b: Int) =
        a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)
}

sealed interface Credentials {
    /** Classic token auth: t = md5(password + salt). The password itself is never sent. */
    data class Password(val username: String, val password: String) : Credentials
    /** OpenSubsonic apiKeyAuthentication extension. */
    data class ApiKey(val apiKey: String) : Credentials
}

class SubsonicRequestBuilder(
    private val endpoint: ServerEndpoint,
    private val credentials: Credentials,
    /**
     * Fallback for servers that reject token auth (error 41, e.g. LDAP-backed accounts): sends the
     * password hex-encoded ("enc:"). Only used after the server asked for it, and shown to the user.
     */
    private val legacyPasswordAuth: Boolean = false,
    private val clientName: String = "MyMusic",
    private val apiVersion: String = "1.16.1",
    private val random: SecureRandom = SecureRandom(),
) {
    fun url(method: String, params: List<Pair<String, String>> = emptyList()): String {
        val auth = when (credentials) {
            is Credentials.Password -> if (legacyPasswordAuth) {
                listOf("u" to credentials.username, "p" to "enc:" + credentials.password.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) })
            } else {
                val salt = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
                listOf("u" to credentials.username, "t" to md5Hex(credentials.password + salt), "s" to salt)
            }
            is Credentials.ApiKey -> listOf("apiKey" to credentials.apiKey)
        }
        val all = auth + listOf("v" to apiVersion, "c" to clientName, "f" to "json") + params
        // ".view" is understood by every implementation (original Subsonic requires it; Navidrome accepts both).
        return "${endpoint.baseUrl}/rest/$method.view?" + all.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        fun md5Hex(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/** Removes secrets from anything that might reach a log, crash report or error message. */
object Redactor {
    private val secretParams = Regex("([?&](?:p|t|s|apiKey|token|password)=)[^&#\\s]*", RegexOption.IGNORE_CASE)
    fun redact(text: String): String = secretParams.replace(text) { it.groupValues[1] + "REDACTED" }
}

/** What this particular server supports, from ping + getOpenSubsonicExtensions. Never assumed. */
data class ServerCapabilities(
    val apiVersion: String,
    val serverType: String?,
    val openSubsonic: Boolean,
    val extensions: Map<String, List<Int>>,
) {
    val songLyrics get() = "songLyrics" in extensions
    val apiKeyAuth get() = "apiKeyAuthentication" in extensions
    val formPost get() = "formPost" in extensions
    val transcodeOffset get() = "transcodeOffset" in extensions
    val multiArtists get() = openSubsonic // OpenSubsonic responses include artists[]/albumArtists[] when present
    /** getArtists/getAlbumList2/search3 (ID3) exist from API 1.8.0. */
    val id3Browsing get() = versionAtLeast(1, 8)
    /** Empty query in search3 lists everything on many servers; used for paged full sync when available. */
    val search3Paging get() = versionAtLeast(1, 8)

    fun versionAtLeast(major: Int, minor: Int): Boolean {
        val p = apiVersion.split('.').mapNotNull { it.toIntOrNull() }
        val ma = p.getOrElse(0) { 0 }; val mi = p.getOrElse(1) { 0 }
        return ma > major || (ma == major && mi >= minor)
    }
}

/** Subsonic error codes → messages a person can act on. */
object SubsonicErrors {
    fun message(code: Int, serverMessage: String?): String = when (code) {
        10 -> "The server rejected the request (missing parameter). It may not support this feature."
        20 -> "This server needs a newer client protocol."
        30 -> "This server is too old for this feature."
        40 -> "Wrong username or password."
        41 -> "This server doesn't accept token login. Enable token auth on the server or use an API key."
        42 -> "This server doesn't support the chosen login method."
        43 -> "Use either a password or an API key, not both."
        44 -> "The API key is not valid."
        50 -> "Your account isn't allowed to do this. Check its permissions on the server."
        60 -> "This feature requires a premium licence on the server."
        70 -> "Not found on the server. It may have been removed or renamed."
        else -> "Server error $code" + (serverMessage?.let { ": ${Redactor.redact(it)}" } ?: "")
    }

    fun isAuthError(code: Int) = code in 40..44
}
