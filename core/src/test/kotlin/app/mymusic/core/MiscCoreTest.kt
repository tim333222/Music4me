package app.mymusic.core

import app.mymusic.core.artist.ArtistResolver
import app.mymusic.core.artist.RawTrack
import app.mymusic.core.catalog.DuplicateDetector
import app.mymusic.core.catalog.TitleParser
import app.mymusic.core.catalog.VersionTag
import app.mymusic.core.lyrics.LrcParser
import app.mymusic.core.lyrics.Lyrics
import app.mymusic.core.lyrics.LyricsSelector
import app.mymusic.core.lyrics.LyricsSourceKind
import app.mymusic.core.lyrics.LyricsTimeline
import app.mymusic.core.lyrics.StructuredLyricsMapper
import app.mymusic.core.subsonic.Credentials
import app.mymusic.core.subsonic.EndpointPolicy
import app.mymusic.core.subsonic.EndpointResult
import app.mymusic.core.subsonic.Redactor
import app.mymusic.core.subsonic.ServerCapabilities
import app.mymusic.core.subsonic.SubsonicErrors
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditionTest {
    @Test
    fun caseJ_differentEditionsAreNeverCollapsed() {
        val raw = listOf(
            RawTrack("1", "Hotel California", "Eagles", albumId = "a1", durationSec = 391),
            RawTrack("2", "Hotel California (Live)", "Eagles", albumId = "a2", durationSec = 432),
            RawTrack("3", "Hotel California - 2013 Remaster", "Eagles", albumId = "a3", durationSec = 391),
            RawTrack("4", "Hotel California (2021 Remaster)", "Eagles", albumId = "a4", durationSec = 391),
            RawTrack("5", "Hotel California", "Eagles", albumId = "a5", durationSec = 392), // same edition, different file
        )
        val res = ArtistResolver().resolve(raw, emptyList())
        assertEquals(5, res.titles.size, "every server track survives")
        val sigs = raw.map { res.titles[it.serverId]!!.editionSignature }
        assertEquals(4, sigs.toSet().size, "original, live, 2013 remaster, 2021 remaster are distinct editions")
        assertTrue(raw.all { res.titles[it.serverId]!!.baseTitle == "Hotel California" })
        val dups = DuplicateDetector.find(raw, res)
        assertEquals(listOf(listOf("1", "5")), dups.map { it.trackIds.sorted() }, "only the identical edition is *suggested* as a duplicate")
    }

    @Test
    fun titleParsing() {
        val a = TitleParser.parse("Lean On (feat. MØ & DJ Snake) [Radio Edit]")
        assertEquals("Lean On", a.baseTitle)
        assertEquals(listOf("MØ", "DJ Snake"), a.featured)
        assertEquals(setOf(VersionTag.RADIO_EDIT), a.versionTags)
        val b = TitleParser.parse("Animals - Martin Garrix Remix")
        assertEquals(listOf("Martin Garrix"), b.remixers)
        assertTrue(VersionTag.REMIX in b.versionTags)
        assertEquals("Animals", b.baseTitle)
        val c = TitleParser.parse("Half - Life")
        assertEquals("Half - Life", c.baseTitle, "a dash that isn't a version note stays in the title")
    }
}

class LyricsTest {
    private val lrc = """
        [ti:Song]
        [ar:Someone]
        [offset:+250]
        [00:10.00]First line
        [00:05.50][00:20.000]Chorus
        [00:15:50]Hundredths format
        garbage line without time
        [00:25.00]
        [01:02:03.4]Hour format
        [00:99.00]invalid seconds
    """.trimIndent()

    @Test
    fun lrcParsesVariantsSortsAndReportsSkips() {
        val l = LrcParser.parse(lrc, LyricsSourceKind.EMBEDDED_OR_SIDECAR)
        assertTrue(l.synced)
        assertEquals(250, l.offsetMs)
        assertEquals("Song", l.displayTitle)
        assertEquals(listOf(5500L, 10000L, 15500L, 20000L, 25000L, 3723400L), l.lines.map { it.startMs })
        assertEquals(listOf("Chorus", "First line", "Hundredths format", "Chorus", "", "Hour format"), l.lines.map { it.text })
        assertEquals(2, l.skippedLines, "garbage + invalid timestamp are reported, not invented")
    }

    @Test
    fun timelineFollowsSeekPauseAndOffsets() {
        val l = LrcParser.parse("[00:01.00]a\n[00:02.00]b\n[00:03.00]c", LyricsSourceKind.SERVER_STRUCTURED)
        val tl = LyricsTimeline(l)
        assertEquals(-1, tl.activeIndex(500))
        assertEquals(0, tl.activeIndex(1000))
        assertEquals(1, tl.activeIndex(2999))
        assertEquals(2, tl.activeIndex(60_000), "after seeking far ahead")
        assertEquals(0, tl.activeIndex(1500), "after seeking back")
        assertEquals(1, tl.activeIndex(1500, userOffsetMs = 600), "manual offset shows lyrics earlier")
        assertEquals(500, tl.msUntilNextLine(1500))
        assertNull(tl.msUntilNextLine(3500))
    }

    @Test
    fun plainLyricsAreNotPretendedSynced() {
        val l = LrcParser.parse("\nJust words\nMore words\n", LyricsSourceKind.SERVER_LEGACY)
        assertFalse(l.synced)
        assertEquals(listOf("Just words", "More words"), l.lines.map { it.text })
        assertEquals(-1, LyricsTimeline(l).activeIndex(10_000))
    }

    @Test
    fun enhancedWordTagsAreStrippedButKept() {
        val l = LrcParser.parse("[00:01.00]<00:01.00>Hello <00:01.50>world", LyricsSourceKind.EMBEDDED_OR_SIDECAR)
        assertEquals("Hello world", l.lines.single().text)
        assertEquals(listOf(1000L, 1500L), l.lines.single().words.map { it.first })
    }

    @Test
    fun structuredLyricsAndSourcePriority() {
        val synced = StructuredLyricsMapper.map(StructuredLyricsMapper.Structured("en", true, 100, listOf(
            StructuredLyricsMapper.Line(2000, "b"), StructuredLyricsMapper.Line(1000, "a"))))
        val translation = synced.copy(language = "de")
        val plainServer = Lyrics(false, listOf(app.mymusic.core.lyrics.LyricLine(null, "x")), "en", source = LyricsSourceKind.SERVER_STRUCTURED)
        val sidecar = LrcParser.parse("[00:01.00]z", LyricsSourceKind.EMBEDDED_OR_SIDECAR)
        assertEquals(listOf("a", "b"), synced.lines.map { it.text })
        val chosen = LyricsSelector.select(listOf(sidecar, plainServer, translation, synced), listOf("en"))
        assertEquals(synced, chosen)
        assertEquals(listOf(translation), LyricsSelector.variants(listOf(sidecar, plainServer, translation, synced), chosen!!))
        assertNull(LyricsSelector.select(listOf(Lyrics(false, emptyList(), source = LyricsSourceKind.SERVER_LEGACY))))
    }
}

class SubsonicProtocolTest {
    @Test
    fun httpsByDefaultAndHttpOnlyAfterExplicitConsent() {
        val ok = assertIs<EndpointResult.Ok>(EndpointPolicy.parse("music.example.com/rest/", false))
        assertEquals("https://music.example.com", ok.endpoint.baseUrl)
        // Plain HTTP always needs confirmation; the warning differs for home network vs. internet.
        val remote = assertIs<EndpointResult.NeedsHttpConfirmation>(EndpointPolicy.parse("http://music.example.com", false))
        assertFalse(remote.isLocal)
        val lan = assertIs<EndpointResult.NeedsHttpConfirmation>(EndpointPolicy.parse("http://192.168.1.20:4533", false))
        assertTrue(lan.isLocal)
        assertTrue(assertIs<EndpointResult.NeedsHttpConfirmation>(EndpointPolicy.parse("http://nas.fritz.box:4533", false)).isLocal)
        val confirmed = assertIs<EndpointResult.Ok>(EndpointPolicy.parse("http://nas.local:4533/navidrome", true))
        assertTrue(confirmed.endpoint.isInsecureHttp)
        assertEquals("http://nas.local:4533/navidrome", confirmed.endpoint.baseUrl)
        assertIs<EndpointResult.Ok>(EndpointPolicy.parse("http://music.example.com", true), "the user's explicit choice is respected")
        assertFalse(assertIs<EndpointResult.Ok>(EndpointPolicy.parse("https://music.example.com", true)).endpoint.isInsecureHttp, "consent never downgrades https")
        assertIs<EndpointResult.Invalid>(EndpointPolicy.parse("https://user:pw@host", false))
        assertTrue(EndpointPolicy.isHttpRequested(" HTTP://nas:4533"))
        assertFalse(EndpointPolicy.isHttpRequested("nas:4533"))
        assertEquals("nas.fritz.box", EndpointPolicy.hostOf("http://nas.fritz.box:4533/x"))
        assertFalse(EndpointPolicy.isLocalHost("8.8.8.8"))
        assertTrue(EndpointPolicy.isLocalHost("172.20.0.5"))
        assertFalse(EndpointPolicy.isLocalHost("172.32.0.5"))
        assertTrue(EndpointPolicy.isPrivateAddress(byteArrayOf(192.toByte(), 168.toByte(), 178.toByte(), 20)))
        assertFalse(EndpointPolicy.isPrivateAddress(byteArrayOf(8, 8, 8, 8)))
    }

    @Test
    fun tokenAuthNeverSendsPasswordAndLogsAreRedacted() {
        val ep = (EndpointPolicy.parse("https://m.example.com", false) as EndpointResult.Ok).endpoint
        val url = SubsonicRequestBuilder(ep, Credentials.Password("alice", "s3cret pw")).url("getSong", listOf("id" to "a b"))
        assertFalse(url.contains("s3cret"))
        assertTrue(url.contains("u=alice") && url.contains("&t=") && url.contains("&s=") && url.contains("id=a%20b"))
        assertTrue(url.startsWith("https://m.example.com/rest/getSong.view?"), "'.view' form works on every server")
        val legacy = SubsonicRequestBuilder(ep, Credentials.Password("alice", "pw"), legacyPasswordAuth = true).url("ping")
        assertTrue(legacy.contains("p=enc%3A7077") && !legacy.contains("&t="), "hex-encoded password only in fallback mode")
        assertFalse(Redactor.redact(legacy).contains("7077"), "fallback password is redacted from logs too")
        val salt = Regex("[?&]s=([0-9a-f]+)").find(url)!!.groupValues[1]
        val token = Regex("[?&]t=([0-9a-f]+)").find(url)!!.groupValues[1]
        assertEquals(SubsonicRequestBuilder.md5Hex("s3cret pw$salt"), token)
        val second = SubsonicRequestBuilder(ep, Credentials.Password("alice", "s3cret pw")).url("ping")
        assertNotEquals(salt, Regex("[?&]s=([0-9a-f]+)").find(second)!!.groupValues[1], "fresh salt per request")
        val redacted = Redactor.redact(url + "&p=plain&apiKey=k")
        assertFalse(redacted.contains(token) || redacted.contains("plain") || redacted.contains("apiKey=k"))
        assertTrue(redacted.contains("u=alice"))
        assertEquals("26719a1196d2a940705a59634eb18eab", SubsonicRequestBuilder.md5Hex("sesame" + "c19b2d"), "Subsonic API documentation example")
    }

    @Test
    fun capabilitiesAndErrors() {
        val caps = ServerCapabilities("1.16.1", "navidrome", true, mapOf("songLyrics" to listOf(1), "formPost" to listOf(1)))
        assertTrue(caps.songLyrics && caps.id3Browsing && caps.versionAtLeast(1, 16))
        assertFalse(caps.apiKeyAuth)
        val old = ServerCapabilities("1.7.0", null, false, emptyMap())
        assertFalse(old.id3Browsing || old.songLyrics)
        assertEquals("Wrong username or password.", SubsonicErrors.message(40, null))
        assertTrue(SubsonicErrors.isAuthError(41))
        assertFalse(SubsonicErrors.message(0, "boom ?t=abc").contains("abc"))
    }
}
