package com.kantiai.voice

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URI
import java.util.zip.ZipFile

/** No entry is written to a file. Even a lying central directory cannot make
 * the inflater return more than the metadata or chapter budget. */
private class Limited(input: InputStream, private var left: Long) : FilterInputStream(input) {
    override fun read(): Int {
        val byte = super.read()
        if (byte != -1) limit(--left >= 0)
        return byte
    }

    override fun read(bytes: ByteArray, start: Int, length: Int): Int {
        val n = super.read(bytes, start, minOf(length.toLong(), left + 1).toInt())
        if (n > 0) {
            left -= n
            limit(left >= 0)
        }
        return n
    }
}

private fun path(base: String, href: String): String {
    // Resolve ../ relative to the OPF, but never allow escaping the archive.
    val ref = URI(href.substringBefore('#').replace(" ", "%20"))
    require(!ref.isAbsolute && ref.rawAuthority == null && ref.rawQuery == null)
    val decoded = ref.path
    require(!decoded.startsWith('/') && '\\' !in decoded && '\u0000' !in decoded)
    val parts = base.substringBeforeLast('/', "").split('/').filter(String::isNotEmpty).toMutableList()
    for (name in decoded.split('/')) when (name) {
        ".." -> { require(parts.isNotEmpty()); parts.removeAt(parts.lastIndex) }
        ".", "" -> Unit
        else -> parts.add(name)
    }
    return parts.joinToString("/").also { limit(it.length <= 1024) }
}

private fun Element.tags(name: String) = getAllElements().filter { it.tagName().substringAfterLast(':') == name }

internal class Epub private constructor(private val zip: ZipFile, fallback: String) : TextVolume() {
    override val kind = "Chapter"
    override val format = "html"
    override val title: String
    override val count get() = chapters.size
    private val chapters: List<String>
    data class Chapter(val unit: Int, val title: String, val anchor: String?)
    val toc: List<Chapter>
    val start: Int
    private val offsets = java.util.concurrent.ConcurrentHashMap<Pair<Int, String>, Position>()
    private val byUnit: Map<Int, List<Chapter>>

    override fun anchors(unit: Int) = byUnit[unit].orEmpty().mapNotNull { it.anchor }.toSet()
    override fun reached(id: String, at: Position) { offsets.putIfAbsent(at.unit to id, at) }
    fun at(c: Chapter) = if (c.anchor == null) Position(c.unit) else offsets[c.unit to c.anchor]
    fun chapter(at: Position): Int = toc.indexOfLast { chapter ->
        chapter.unit < at.unit || (chapter.unit == at.unit && (this.at(chapter)?.block ?: Int.MAX_VALUE) <= at.block)
    }.coerceAtLeast(0)

    init {
        limit(zip.size() <= 12000)
        var total = 0L
        val names = HashSet<String>()
        for (item in zip.entries()) {
            limit(item.name.length <= 1024 && item.size in 0..(16L shl 20) && names.add(item.name))
            require(!item.name.startsWith('/') && ".." !in item.name.split('/') && '\\' !in item.name)
            total += item.size
            limit(total <= MAX_TOTAL)
        }
        val root = xml("META-INF/container.xml").tags("rootfile").first()
        val opf = path("", root.attr("full-path"))
        val pkg = xml(opf)
        val meta = pkg.tags("metadata").first()
        title = meta.tags("title").firstOrNull()?.text()?.label()?.ifEmpty { fallback } ?: fallback
        checkLanguage(meta.tags("language").firstOrNull()?.text().orEmpty())
        val entries = pkg.tags("item").associateBy { it.id() }
        val spine = pkg.tags("spine").first()
        val items = spine.tags("itemref").filter { it.attr("linear") != "no" }
        limit(items.size <= 4096)
        chapters = items.mapNotNull {
            val id = it.attr("idref")
            val item = requireNotNull(entries[id])
            if (id == "coverpage-wrapper" || item.attr("media-type").startsWith("image/")) null
            else path(opf, item.attr("href"))
        }
        require(chapters.isNotEmpty() && chapters.all { it in names })
        limit(chapters.sumOf { zip.getEntry(it).size } <= MAX_TOTAL)
        val labels = LinkedHashMap<String, LinkedHashMap<String?, String>>()
        val tocFile = entries[spine.attr("toc")] ?: entries.values.firstOrNull {
            it.attr("properties").split(' ').contains("nav") || it.attr("media-type") == "application/x-dtbncx+xml"
        }
        if (tocFile != null) {
            val file = path(opf, tocFile.attr("href"))
            if (file in names) {
                val contents = xml(file)
                val nav = contents.tags("navMap").firstOrNull()
                    ?: contents.tags("nav").firstOrNull { "toc" in it.attr("epub:type") } ?: contents
                for (link in nav.select("a[href], content[src]").take(4096)) {
                    val ncx = link.hasAttr("src")
                    val ref = link.attr(if (ncx) "src" else "href")
                    val dest = runCatching { path(file, ref) }.getOrNull() ?: continue
                    if (ref.endsWith("#pg-footer-heading")) continue
                    val anchor = ref.substringAfter('#', "").takeIf { it.isNotEmpty() }
                    val label = if (ncx) link.parent()?.children()?.firstOrNull { it.tagName() == "navLabel" }?.text() else link.text()
                    if (!label.isNullOrBlank()) labels.getOrPut(dest) { linkedMapOf() }.putIfAbsent(anchor, label.label())
                }
            }
        }
        val points = mutableListOf<Chapter>()
        for ((i, name) in chapters.withIndex()) {
            val links = labels[name]
            if (links.isNullOrEmpty()) points += Chapter(i, super.label(i), null)
            else for ((anchor, label) in links) points += Chapter(i, label, anchor)
            limit(points.size <= 8192)
        }
        toc = points
        byUnit = points.groupBy { it.unit }
        // Gutenberg includes its licence and contents before the story. Keep
        // those accessible but start on the first chapter when identified.
        start = if (items.any { it.attr("idref") == "pg-header" })
            toc.indexOfFirst { Regex("""(?i)\bchapter\s+(?:1|i|one)\b""").containsMatchIn(it.title) } else -1
    }

    private fun entry(name: String, max: Long): InputStream {
        val item = requireNotNull(zip.getEntry(name))
        limit(item.size <= max)
        return Limited(zip.getInputStream(item), item.size)
    }

    private fun xml(name: String): Element {
        val data = entry(name, 1024L * 1024).use { it.readBytes().toString(Charsets.UTF_8) }
        limit(data.count { it == '<' } <= 32000)
        // jsoup XML mode treats declarations as data and has no external resolver.
        return Jsoup.parse(data, "", Parser.xmlParser())
    }

    override fun input(unit: Int) = entry(chapters[unit], 16L * 1024 * 1024)
    override fun label(unit: Int) = byUnit[unit]?.firstOrNull()?.title ?: super.label(unit)
    override fun close() = try { super.close() } finally { zip.close() }

    companion object {
        private const val MAX_TOTAL = 256L * 1024 * 1024
        fun open(file: File, fallback: String): Epub {
            // Check the directory before ZipFile allocates an index for it. No ZIP64.
            RandomAccessFile(file, "r").use { f ->
                val tail = ByteArray(minOf(f.length(), 65557).toInt())
                f.seek(f.length() - tail.size)
                f.readFully(tail)
                fun byte(i: Int) = tail[i].toInt() and 255
                fun word(i: Int) = byte(i) + 256 * byte(i + 1)
                val end = (tail.size - 22 downTo 0).first { word(it) == 0x4b50 && word(it + 2) == 0x0605 && it + 22 + word(it + 20) == tail.size }
                limit(word(end + 10) <= 12000 && word(end + 12) + 65536L * word(end + 14) <= 4L * 1024 * 1024)
            }
            val zip = ZipFile(file)
            try { return Epub(zip, fallback) } catch (t: Throwable) { zip.close(); throw t }
        }
    }
}
