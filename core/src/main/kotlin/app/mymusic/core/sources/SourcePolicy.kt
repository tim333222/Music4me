package app.mymusic.core.sources

import java.text.Normalizer

/** Licence of a track from an external source, and what it allows. */
data class LicenseInfo(val kind: Kind, val label: String, val url: String?) {
    enum class Kind { PUBLIC_DOMAIN, CREATIVE_COMMONS, UNKNOWN }

    /** A private copy in your own library is fine for public-domain and every Creative Commons licence (incl. NC/ND). */
    val allowsPersonalCopy: Boolean get() = kind != Kind.UNKNOWN

    /** CC BY… licences require naming the author — shown in the app and saved next to the file. */
    val requiresAttribution: Boolean get() = kind == Kind.CREATIVE_COMMONS && !label.startsWith("CC0")
}

object LicensePolicy {
    private val cc = Regex("creativecommons\\.org/licenses/([a-z-]+)/(\\d(?:\\.\\d)?)", RegexOption.IGNORE_CASE)

    fun classify(url: String?): LicenseInfo {
        val u = url?.trim().orEmpty()
        if (u.isEmpty()) return LicenseInfo(LicenseInfo.Kind.UNKNOWN, "Lizenz unbekannt", null)
        if (Regex("creativecommons\\.org/(publicdomain/(zero|mark))", RegexOption.IGNORE_CASE).containsMatchIn(u)) {
            return LicenseInfo(LicenseInfo.Kind.PUBLIC_DOMAIN, if (u.contains("zero", true)) "CC0 (gemeinfrei)" else "Gemeinfrei", u)
        }
        cc.find(u)?.let { m ->
            val parts = m.groupValues[1].uppercase()
            return LicenseInfo(LicenseInfo.Kind.CREATIVE_COMMONS, "CC $parts ${m.groupValues[2]}", u)
        }
        return LicenseInfo(LicenseInfo.Kind.UNKNOWN, "Lizenz unbekannt", u)
    }
}

/**
 * File names for imports into your NAS. Everything that comes from the internet (titles, artist names) is
 * treated as hostile: no path separators, no "..", no control characters, no reserved names, bounded length.
 */
object SafePath {
    private val allowedExt = setOf("mp3", "ogg", "opus", "flac", "m4a", "aac", "wav")
    private val reserved = setOf("con", "prn", "aux", "nul") + (1..9).flatMap { listOf("com$it", "lpt$it") }

    fun segment(raw: String?, fallback: String = "Unbekannt"): String {
        var s = Normalizer.normalize(raw.orEmpty(), Normalizer.Form.NFC)
        s = s.filter { !it.isISOControl() && it != '\u202E' && it != '\u202D' } // incl. right-to-left override tricks
        s = s.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        s = s.replace(Regex("\\s+"), " ").trim().trim('.', ' ')
        if (s.isEmpty() || s == "." || s == ".." || s.lowercase().substringBefore('.') in reserved) s = fallback
        return s.take(80).trimEnd('.', ' ').ifEmpty { fallback }
    }

    fun extension(mimeOrName: String?): String {
        val v = mimeOrName.orEmpty().lowercase()
        val fromName = v.substringAfterLast('.', "").takeIf { it in allowedExt }
        return fromName ?: when {
            "mpeg" in v || "mp3" in v -> "mp3"
            "ogg" in v -> "ogg"
            "opus" in v -> "opus"
            "flac" in v -> "flac"
            "mp4" in v || "m4a" in v || "aac" in v -> "m4a"
            "wav" in v -> "wav"
            else -> "mp3"
        }
    }

    /** Relative path below the WebDAV music folder: MyMusic-Import/Artist/Album/Title.ext */
    fun importPath(artist: String?, album: String?, title: String?, ext: String): List<String> = listOf(
        "MyMusic-Import", segment(artist), segment(album, "Singles"),
        segment(title, "Titel") + "." + (ext.lowercase().takeIf { it in allowedExt } ?: "mp3"),
    )
}

/** Checks the first bytes of a file: is it really audio (MP3, Ogg/Opus, FLAC, M4A/AAC, WAV)? */
object AudioSniff {
    fun isAudio(h: ByteArray): Boolean {
        if (h.size < 12) return false
        fun at(i: Int, s: String) = s.indices.all { h[i + it] == s[it].code.toByte() }
        return at(0, "ID3") ||                                                   // MP3 with ID3 tag
            ((h[0].toInt() and 0xFF) == 0xFF && (h[1].toInt() and 0xE0) == 0xE0) || // MPEG / ADTS frame sync
            at(0, "OggS") || at(0, "fLaC") ||
            (at(4, "ftyp") && (at(8, "M4A") || at(8, "mp4") || at(8, "isom") || at(8, "M4B") || at(8, "dash"))) ||
            (at(0, "RIFF") && at(8, "WAVE"))
    }

    val audioExtensions = setOf("mp3", "ogg", "opus", "flac", "m4a", "aac", "wav")
}
