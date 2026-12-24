package dev.kvba.reader

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

/** Parse the publisher's authenticated RSS in memory. No WebView, media or external entities. */
internal class Issue(xml: ByteArray) {
    @JvmField val name: String
    @JvmField val stories: List<Story>
    val byId: Map<String, Story>

    init {
        require(xml.size <= Feed.LIMIT)
        val text = xml.decodeToString(throwOnInvalidSequence = true)
        require("<!" !in text && text.indexOf("<?", 1) < 0 && text.count { it == '<' } <= 1024)
        val builder = DocumentBuilderFactory.newInstance().apply { isExpandEntityReferences = false }.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw IllegalArgumentException() }
        val root = builder.parse(InputSource(text.reader())).documentElement
        require(root.tagName == "rss")
        val channel = root.getElementsByTagName("channel").item(0) as Element
        name = channel.field("title").removeSuffix(" · 简报")
        val items = channel.getElementsByTagName("item")
        require(name.isNotEmpty() && items.length <= 50)
        stories = List(items.length) { Story(items.item(it) as Element) }
        byId = stories.associateBy { it.id }
        require(byId.size == stories.size)
    }

    fun arrivals(previous: Issue?, read: Set<String>): List<Story> {
        if (previous == null) return emptyList()
        return stories.filter { it.id !in previous.byId && it.id !in read && (it.pending() || it.digest()) }
    }

    fun originalOf(story: Story) = if (story.correction()) byId[story.id.substringBeforeLast("-c")] else null

    class Story(item: Element) {
        val id = item.field("guid").also { require(it.matches(Regex("brief-[0-9a-f]{24}(-c[0-9]+)?"))) }
        @JvmField val title = item.field("title")
        val category = item.field("category")
        val summary = item.field("description")
        @JvmField val time = ZonedDateTime.parse(item.field("pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        @JvmField val paragraphs = item.field("content:encoded")
            .replace("<strong>", "").replace("</strong>", "").replace("<p>", "")
            .split("</p>").dropLastWhile { it.isEmpty() }.map {
                it.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                    .replace("&apos;", "'").replace("&amp;", "&")
            }.toTypedArray().also { require(it.size in 3..4) }
        fun pending() = category == "待确认"
        fun digest() = category == "进展汇总"
        fun correction() = id.length > 30
        fun teaser(): String {
            val next = paragraphs.firstOrNull { it.startsWith("下一步　") }?.substringAfter('　')?.substringBefore('\n')
            if (pending() && "失败" in title && !next.isNullOrBlank()) return next.replaceAfter("。", "")
            return paragraphs.first().substringBefore('\n').ifEmpty { summary }.removePrefix("$title。")
        }
    }
}

private fun Element.field(tag: String) =
    generateSequence(firstChild) { it.nextSibling }.first { it.nodeName == tag }.textContent
