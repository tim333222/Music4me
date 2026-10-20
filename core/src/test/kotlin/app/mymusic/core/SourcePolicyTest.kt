package app.mymusic.core

import app.mymusic.core.sources.LicenseInfo
import app.mymusic.core.sources.LicensePolicy
import app.mymusic.core.sources.SafePath
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourcePolicyTest {
    @Test
    fun licences() {
        LicensePolicy.classify("http://creativecommons.org/licenses/by-nc-sa/3.0/").let {
            assertEquals(LicenseInfo.Kind.CREATIVE_COMMONS, it.kind); assertEquals("CC BY-NC-SA 3.0", it.label)
            assertTrue(it.allowsPersonalCopy); assertTrue(it.requiresAttribution)
        }
        LicensePolicy.classify("https://creativecommons.org/publicdomain/zero/1.0/").let {
            assertEquals(LicenseInfo.Kind.PUBLIC_DOMAIN, it.kind); assertTrue(it.allowsPersonalCopy); assertFalse(it.requiresAttribution)
        }
        assertFalse(LicensePolicy.classify(null).allowsPersonalCopy, "no licence → stream only, never copied to the NAS")
        assertFalse(LicensePolicy.classify("https://example.com/terms").allowsPersonalCopy)
        assertFalse(LicensePolicy.classify("https://evil.example/creativecommons.org-licenses").allowsPersonalCopy)
    }

    @Test
    fun hostileNamesCannotEscapeTheImportFolder() {
        val p = SafePath.importPath("../../etc", "..", "passwd\u0000", "mp3")
        assertEquals("MyMusic-Import", p[0])
        assertTrue(p.none { it == ".." || it == "." || it.contains('/') || it.contains('\\') || it.contains('\u0000') }, "$p")
        assertEquals("Singles", SafePath.importPath("A", null, "B", "mp3")[2])
        assertEquals("_ _ x", SafePath.segment("/ \\ x"))
        assertEquals("Unbekannt", SafePath.segment("   ..  "))
        assertEquals("Unbekannt", SafePath.segment("CON.mp3"), "Windows-reserved names are replaced")
        assertTrue(SafePath.segment("a".repeat(500)).length <= 80)
        assertEquals("Song exe.png", SafePath.segment("Song \u202Eexe.png"), "right-to-left override (disguises file types) is removed")
        assertEquals("mp3", SafePath.importPath("A", "B", "C", "exe").last().substringAfterLast('.'), "only audio extensions")
        assertEquals("flac", SafePath.extension("audio/flac"))
        assertEquals("ogg", SafePath.extension("track.ogg"))
    }

    @Test
    fun onlyRealAudioPassesTheContentCheck() {
        fun b(vararg x: Int) = ByteArray(16).also { x.forEachIndexed { i, v -> it[i] = v.toByte() } }
        fun s(t: String) = (t.toByteArray() + ByteArray(16)).copyOf(16)
        assertTrue(app.mymusic.core.sources.AudioSniff.isAudio(s("ID3\u0004")))
        assertTrue(app.mymusic.core.sources.AudioSniff.isAudio(b(0xFF, 0xFB, 0x90)))
        assertTrue(app.mymusic.core.sources.AudioSniff.isAudio(s("OggS")))
        assertTrue(app.mymusic.core.sources.AudioSniff.isAudio(s("fLaC")))
        assertTrue(app.mymusic.core.sources.AudioSniff.isAudio(s("\u0000\u0000\u0000\u0020ftypM4A ")))
        assertTrue(app.mymusic.core.sources.AudioSniff.isAudio(s("RIFF\u0000\u0000\u0000\u0000WAVE")))
        assertFalse(app.mymusic.core.sources.AudioSniff.isAudio(s("PK\u0003\u0004")), "zip / apk")
        assertFalse(app.mymusic.core.sources.AudioSniff.isAudio(s("MZ")), "windows executable")
        assertFalse(app.mymusic.core.sources.AudioSniff.isAudio(s("<!DOCTYPE html>")), "an error page posing as a file")
        assertFalse(app.mymusic.core.sources.AudioSniff.isAudio(s("\u007FELF")), "linux binary")
        assertFalse(app.mymusic.core.sources.AudioSniff.isAudio(ByteArray(3)))
    }
}
