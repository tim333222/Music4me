package app.mymusic.core

import app.mymusic.core.podcast.Opml
import app.mymusic.core.podcast.PodcastText
import app.mymusic.core.podcast.RssParser
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PodcastTest {
    private val feed = """<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:content="http://purl.org/rss/1.0/modules/content/">
<channel>
  <title>Der Test &amp; Podcast</title>
  <link>https://example.com</link>
  <itunes:author>Anna Beispiel</itunes:author>
  <description><![CDATA[<p>Über <b>Musik</b> und mehr.</p>]]></description>
  <itunes:image href="https://example.com/cover.jpg"/>
  <image><url>https://example.com/fallback.jpg</url></image>
  <item>
    <title>Folge 1: Anfang</title>
    <guid isPermaLink="false">ep-1</guid>
    <pubDate>Mon, 05 Oct 2026 08:00:00 +0200</pubDate>
    <itunes:duration>01:02:03</itunes:duration>
    <enclosure url="https://cdn.example.com/1.mp3" type="audio/mpeg" length="123"/>
    <content:encoded><![CDATA[<p>Erste&nbsp;Zeile<br/>Zweite Zeile</p>]]></content:encoded>
    <description>kurz</description>
  </item>
  <item>
    <title>Folge 2</title>
    <pubDate>Tue, 13 Oct 2026 08:00:00 GMT</pubDate>
    <itunes:duration>45:30</itunes:duration>
    <itunes:image href="https://example.com/ep2.jpg"/>
    <enclosure url="https://cdn.example.com/2.m4a" type="audio/x-m4a"/>
  </item>
  <item>
    <title>Nur ein Blogpost ohne Audio</title>
    <guid>blog</guid>
  </item>
</channel>
</rss>"""

    @Test
    fun parsesRealWorldFeed() {
        val f = RssParser.parse(feed)
        assertEquals("Der Test & Podcast", f.title)
        assertEquals("Anna Beispiel", f.author)
        assertEquals("https://example.com/cover.jpg", f.imageUrl, "itunes:image wins over <image>")
        assertEquals("Über Musik und mehr.", f.description)
        assertEquals(2, f.episodes.size, "items without audio are skipped")
        val (newest, older) = f.episodes
        assertEquals("Folge 2", newest.title, "newest first")
        assertEquals("https://cdn.example.com/2.m4a", newest.guid, "missing guid → enclosure URL")
        assertEquals(2730, newest.durationSec)
        assertEquals("https://example.com/ep2.jpg", newest.imageUrl)
        assertEquals("ep-1", older.guid)
        assertEquals(3723, older.durationSec)
        assertEquals("Erste Zeile\nZweite Zeile", older.description, "content:encoded preferred, HTML stripped")
        assertNotNull(older.publishedAtMs)
        assertTrue(newest.publishedAtMs!! > older.publishedAtMs!!)
    }

    @Test
    fun durationsAndDates() {
        assertEquals(3723, PodcastText.parseDuration("1:02:03"))
        assertEquals(125, PodcastText.parseDuration("125"))
        assertEquals(125, PodcastText.parseDuration("125.7"))
        assertNull(PodcastText.parseDuration("unbekannt"))
        assertNull(PodcastText.parseDuration(""))
        assertNotNull(PodcastText.parseDate("Wed, 1 Jul 2026 10:00:00 +0000"))
        assertNotNull(PodcastText.parseDate("2026-07-01T10:00:00+02:00"))
        assertNull(PodcastText.parseDate("gestern"))
    }

    @Test
    fun opmlRoundTripAndOtherApps() {
        val entries = listOf(Opml.Entry("A & B", "https://a.example/feed"), Opml.Entry("C", "https://c.example/rss?x=1&y=2"))
        assertEquals(entries, Opml.parse(Opml.write(entries)))
        val foreign = """<opml version="1.0"><body><outline text="Gruppe"><outline text="Pod" type="rss" xmlUrl="https://p.example/f"/></outline></body></opml>"""
        assertEquals(listOf(Opml.Entry("Pod", "https://p.example/f")), Opml.parse(foreign), "nested folders from other apps")
    }

    @Test
    fun hostileFeedDoesNotReadLocalFiles() {
        val evil = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><title>&x;</title></channel></rss>"""
        val title = runCatching { RssParser.parse(evil).title }.getOrDefault("rejected")
        assertTrue(!title.contains("root:"), "external entities are never resolved")
    }
}
