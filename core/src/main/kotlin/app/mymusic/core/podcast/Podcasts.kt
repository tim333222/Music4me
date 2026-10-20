package app.mymusic.core.podcast

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.io.StringReader
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

data class FeedEpisode(
    val guid: String,
    val title: String,
    val description: String,
    val audioUrl: String,
    val mimeType: String?,
    val publishedAtMs: Long?,
    val durationSec: Int?,
    val imageUrl: String?,
)

data class Feed(
    val title: String,
    val author: String?,
    val description: String,
    val imageUrl: String?,
    val link: String?,
    /** Newest first; only items with an audio enclosure. */
    val episodes: List<FeedEpisode>,
)

/** Small helpers for the messy reality of podcast feeds. */
object PodcastText {
    /** "01:02:03", "62:03", "3723", "3723.5" → seconds. */
    fun parseDuration(raw: String?): Int? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (':' in s) {
            val parts = s.split(':').map { it.trim().toDoubleOrNull() ?: return null }
            return parts.fold(0.0) { acc, p -> acc * 60 + p }.toInt().takeIf { it > 0 }
        }
        return s.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
    }

    private val rfc822 = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss zzz",
        "dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z", "EEE, dd MMM yyyy HH:mm zzz", "EEE, dd MMM yyyy",
    )

    /** RFC 822 dates (what RSS uses) and ISO 8601; null if unreadable. */
    fun parseDate(raw: String?): Long? {
        val s = raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        if (s.isEmpty()) return null
        for (p in rfc822) {
            val f = SimpleDateFormat(p, Locale.US).apply { isLenient = true }
            runCatching { return f.parse(s)!!.time }
        }
        return runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    }

    private val entities = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&nbsp;" to " ")

    /** Show notes are HTML; keep the text and paragraph breaks only. */
    fun stripHtml(html: String): String {
        var t = html.replace(Regex("(?i)<br\\s*/?>|</p>|</li>|</h[1-6]>"), "\n")
        t = t.replace(Regex("<[^>]*>"), "")
        entities.forEach { (k, v) -> t = t.replace(k, v) }
        t = t.replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        return t.lines().map { it.trim() }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }
}

/** Reads RSS 2.0 podcast feeds (incl. iTunes/podcast namespaces). Uses SAX so it runs on the JVM and on Android. */
object RssParser {
    fun parse(input: InputStream): Feed = parse(InputSource(input))
    fun parse(xml: String): Feed = parse(InputSource(StringReader(xml)))

    private fun parse(source: InputSource): Feed {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
        // Feeds come from the internet: never resolve external entities.
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        val h = Handler()
        factory.newSAXParser().parse(source, h)
        return Feed(
            title = h.channel["title"]?.trim().orEmpty().ifEmpty { "Podcast" },
            author = (h.channel["itunes:author"] ?: h.channel["author"] ?: h.channel["managingEditor"])?.trim()?.ifEmpty { null },
            description = PodcastText.stripHtml(h.channel["itunes:summary"]?.takeIf { it.isNotBlank() } ?: h.channel["description"].orEmpty()),
            imageUrl = h.channelImage ?: h.channel["image/url"]?.trim(),
            link = h.channel["link"]?.trim(),
            episodes = h.items.mapNotNull { it.toEpisode() }.sortedByDescending { it.publishedAtMs ?: 0L },
        )
    }

    private class Item {
        val fields = HashMap<String, String>()
        var audioUrl: String? = null
        var mime: String? = null
        var image: String? = null

        fun toEpisode(): FeedEpisode? {
            val url = audioUrl?.trim()?.takeIf { it.startsWith("http") } ?: return null
            val title = fields["title"]?.trim().orEmpty().ifEmpty { "Folge" }
            val date = PodcastText.parseDate(fields["pubDate"])
            val desc = fields["content:encoded"]?.takeIf { it.isNotBlank() } ?: fields["description"]?.takeIf { it.isNotBlank() } ?: fields["itunes:summary"].orEmpty()
            return FeedEpisode(
                guid = fields["guid"]?.trim()?.ifEmpty { null } ?: url,
                title = title, description = PodcastText.stripHtml(desc), audioUrl = url, mimeType = mime,
                publishedAtMs = date, durationSec = PodcastText.parseDuration(fields["itunes:duration"]), imageUrl = image,
            )
        }
    }

    private class Handler : DefaultHandler() {
        val channel = HashMap<String, String>()
        var channelImage: String? = null
        val items = ArrayList<Item>()
        private var item: Item? = null
        private val stack = ArrayDeque<String>()
        private val text = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
            stack.addLast(qName)
            text.setLength(0)
            when (qName) {
                "item", "entry" -> item = Item()
                "enclosure" -> item?.let { i ->
                    val type = attrs.getValue("type")
                    if (i.audioUrl == null || type?.startsWith("audio") == true) { i.audioUrl = attrs.getValue("url"); i.mime = type }
                }
                "media:content" -> item?.let { i ->
                    val type = attrs.getValue("type")
                    if (i.audioUrl == null && (type?.startsWith("audio") == true)) { i.audioUrl = attrs.getValue("url"); i.mime = type }
                }
                "itunes:image" -> attrs.getValue("href")?.let { href -> if (item != null) item!!.image = href else if (channelImage == null) channelImage = href }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) { text.append(ch, start, length) }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            val value = text.toString()
            stack.removeLastOrNull()
            val parent = stack.lastOrNull()
            val i = item
            when {
                qName == "item" || qName == "entry" -> { i?.let { items += it }; item = null }
                i != null -> if (value.isNotBlank()) i.fields.putIfAbsent(qName, value)
                qName == "url" && parent == "image" -> channel.putIfAbsent("image/url", value)
                parent == "channel" && value.isNotBlank() -> channel.putIfAbsent(qName, value)
            }
            text.setLength(0)
        }
    }
}

/** OPML: the standard way to move podcast subscriptions between apps. */
object Opml {
    data class Entry(val title: String, val feedUrl: String)

    fun parse(xml: String): List<Entry> {
        val out = ArrayList<Entry>()
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        factory.newSAXParser().parse(InputSource(StringReader(xml)), object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
                if (qName.equals("outline", true)) {
                    val url = attrs.getValue("xmlUrl") ?: attrs.getValue("xmlurl") ?: return
                    out += Entry(attrs.getValue("title") ?: attrs.getValue("text") ?: url, url.trim())
                }
            }
        })
        return out.distinctBy { it.feedUrl }
    }

    fun write(entries: List<Entry>): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<opml version="2.0"><head><title>MyMusic Podcasts</title></head><body>""")
            entries.forEach { appendLine("""  <outline type="rss" text="${esc(it.title)}" title="${esc(it.title)}" xmlUrl="${esc(it.feedUrl)}"/>""") }
            appendLine("</body></opml>")
        }
    }
}
