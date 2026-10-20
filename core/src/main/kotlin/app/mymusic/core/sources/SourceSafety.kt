package app.mymusic.core.sources

import java.net.URI

/**
 * Safety rules for user-added sources. Sources are configuration only (address, login) — never code — and
 * everything coming from them is treated as untrusted data.
 */
object SourceSafety {
    const val MAX_URL_LENGTH = 2048

    /**
     * A clean http(s) URL or null. Rejects other schemes (file:, content:, javascript:, intent:…), credentials
     * embedded in the URL, control characters and absurd lengths. Plain http only when explicitly allowed.
     */
    fun normalizeUrl(input: String, allowHttp: Boolean = false): String? {
        var s = input.trim()
        if (s.isEmpty() || s.length > MAX_URL_LENGTH) return null
        if (s.any { it.isISOControl() || it.isWhitespace() }) return null
        if (!s.contains("://")) s = "https://$s"
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && !(scheme == "http" && allowHttp)) return null
        if (uri.rawUserInfo != null) return null // "https://user:pass@host" leaks secrets into logs and caches
        val host = uri.host ?: return null
        if (host.isBlank()) return null
        return s.trimEnd('/')
    }

    /** Stream addresses from an .m3u/.m3u8 or .pls playlist (only http/https entries). */
    fun parsePlaylist(text: String): List<String> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val urls = if (lines.any { it.startsWith("[playlist]", ignoreCase = true) || it.matches(Regex("(?i)file\\d+=.*")) }) {
            lines.mapNotNull { l -> Regex("(?i)^file\\d+=(.+)$").find(l)?.groupValues?.get(1)?.trim() }
        } else lines.filterNot { it.startsWith("#") }
        return urls.mapNotNull { normalizeUrl(it, allowHttp = true) }.distinct()
    }
}
