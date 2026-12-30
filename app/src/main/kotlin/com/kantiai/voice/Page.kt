package com.kantiai.voice

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.zip.GZIPInputStream

/** Something to read: a title, where it came from, and its paragraphs with a line break between them. */
data class Reading(val title: String, val source: String, val text: String)

/** Why a page cannot be read, in words for the person who shared it. */
class PageProblem(message: String, val again: Boolean) : IOException(message)

/**
 * Loads the one page a person shared and keeps its title and its text. No scripts run, no pictures or other files are loaded,
 * no cookies are kept and nobody signs in. A page that shows its text only after a sign-in stays unread.
 */
object Page {
    private const val AGENT = "Mozilla/5.0 (Linux; Android; Mobile) KantiVoice/1.0 (+https://kantiai.com)"
    private const val MOST = 8 * 1024 * 1024
    private val LINK = Regex("""https?://[^\s\p{Z}<>"“”]+""", RegexOption.IGNORE_CASE)

    private val BETWEEN_LINKS = Regex("""[,;](?=https?://)""", RegexOption.IGNORE_CASE)

    /** Only a bare address or one short title above an address is a browser share. */
    fun linkIn(shared: String): String? {
        val lines = shared.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(3).toList()
        if (lines.size !in 1..2) return null
        if (lines.size == 2 && (lines.first().length >= 200 || LINK.containsMatchIn(lines.first()))) return null
        val address = lines.last()
        if (!LINK.matches(address) || BETWEEN_LINKS.containsMatchIn(address)) return null
        return webAddress(address)
    }

    /** Preserve order for the chooser. A repeated address needs only one button. */
    fun linksIn(shared: String): List<String> =
        LINK.findAll(shared).flatMap { BETWEEN_LINKS.splitToSequence(it.value) }
            .mapNotNull(::webAddress).distinct().toList()

    private fun webAddress(raw: String): String? {
        val link = bare(raw)
        if (link.length > 8192 || '\\' in link || link.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) return null
        val url = try { URL(link) } catch (_: IOException) { return null }
        if (url.host.isBlank() || url.userInfo != null || url.port > 65535) return null
        return link
    }

    /** Keep balanced brackets in an address such as /wiki/Mercury_(planet).
     * Count once even if a note ends with thousands of punctuation marks. */
    private fun bare(link: String): String {
        var round = 0
        var square = 0
        for (c in link) when (c) {
            '(' -> round++
            ')' -> round--
            '[' -> square++
            ']' -> square--
        }
        var end = link.length
        while (end > 0) {
            when (link[end - 1]) {
                ')' -> if (round < 0) round++ else break
                ']' -> if (square < 0) square++ else break
                in ".,';!\u2019" -> Unit
                else -> break
            }
            end--
        }
        return link.substring(0, end)
    }

    fun load(link: String): Reading {
        var url = secure(link)
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", AGENT)
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9")
                c.setRequestProperty("Accept-Language", "en")
                c.setRequestProperty("Accept-Encoding", "gzip")
                val code = c.responseCode
                if (code in 300..399 && code != 304) {
                    val to = c.getHeaderField("Location") ?: throw PageProblem("This page sent us nowhere.", false)
                    url = secure(URI(url).resolve(to.replace(" ", "%20")).toString())
                    return@repeat
                }
                when {
                    code == 401 || code == 402 || code == 403 || code == 451 -> throw PageProblem("This page is not open to everyone, so Kanti cannot read it. You can select its text in your browser and share that.", false)
                    code == 404 || code == 410 -> throw PageProblem("There is no page at this link.", false)
                    code == 429 || code >= 500 -> throw PageProblem("The website is not answering right now.", true)
                    code != 200 -> throw PageProblem("The website answered with error $code.", true)
                }
                val type = c.contentType?.lowercase() ?: "text/html"
                val body = c.inputStream.let { if (c.contentEncoding.equals("gzip", true)) GZIPInputStream(it) else it }.use { stream ->
                    val out = ByteArrayOutputStream()
                    val block = ByteArray(32 * 1024)
                    while (true) {
                        val n = stream.read(block)
                        if (n < 0) break
                        out.write(block, 0, n)
                        if (out.size() > MOST) throw PageProblem("This page is too big to read.", false)
                    }
                    out.toByteArray()
                }
                val charset = Regex("charset=\"?([\\w-]+)").find(type)?.groupValues?.get(1)
                val host = URL(url).host.removePrefix("www.")
                return when {
                    "html" in type || "xml" in type -> article(Jsoup.parse(ByteArrayInputStream(body), charset, url), host)
                    type.startsWith("text/") -> plain(String(body, runCatching { charset(charset ?: "utf-8") }.getOrDefault(Charsets.UTF_8)), host)
                    else -> throw PageProblem("This link opens a file, not a page of text.", false)
                }
            } finally {
                c.disconnect()
            }
        }
        throw PageProblem("This page keeps sending us somewhere else.", false)
    }

    private fun secure(link: String): String {
        val u = link.trim()
        val s = if (u.startsWith("http://", true)) "https://" + u.substring(7) else u
        if (!s.startsWith("https://", true)) throw PageProblem("This is not a link to a web page.", false)
        return s.substringBefore('#')
    }

    private fun plain(text: String, host: String): Reading {
        if (text.isBlank()) throw PageProblem("This page has no text to read.", false)
        val title = text.lineSequence().firstOrNull { it.isNotBlank() }!!.trim().take(80)
        return Reading(title, host, text.trim())
    }

    // ---- finding the article ----
    private const val JUNK = "script,style,noscript,template,iframe,object,embed,svg,canvas,video,audio,form,button,input,select,textarea,nav,aside,footer,dialog,menu," +
        "figure,figcaption,table.infobox,table.navbox,table.ambox,table.metadata,.navbox,.infobox,.sidebar,.reflist,.references,.reference,.mw-editsection,.hatnote,.toc,#toc,.noprint,.mw-jump-link,.shortdescription," +
        ".mw-empty-elt,.catlinks,.printfooter,sup.reference,math annotation,[hidden],[aria-hidden=true],[role=navigation],[role=banner],[role=contentinfo],[role=complementary],[role=dialog],[role=search]"
    private val BAD = Regex("""(?:^|[\s_-])(?:comments?|disqus|share|sharing|social|related|recent[-_ ]?(?:articles|posts|entries)|recommend\w*|promo\w*|newsletter|subscribe|signup|cookies?|consent|advert\w*|ads?|sponsor\w*|breadcrumbs?|byline|pagination|pager|popup|modal|sidebar|widget|footer|menu|toolbar|tags)(?:$|[\s_-])""", RegexOption.IGNORE_CASE)
    private const val BLOCKS = "p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dd,dt,td"
    private val END_PARTS = setOf("references", "external links", "see also", "notes", "further reading", "bibliography", "citations", "sources", "notes and references", "footnotes")

    internal fun article(doc: Document, host: String): Reading {
        val title = title(doc)
        val body = doc.body()
        body.select(JUNK).remove()
        for (e in body.select("div,section,ul,ol,p,span,header")) {
            val name = e.className() + " " + e.id()
            if (e.parent() != null && name.length > 1 && BAD.containsMatchIn(name) && share(e, body) < 0.4) e.remove()
        }
        val root = root(body)
        val out = StringBuilder()
        write(root, out)
        val paragraphs = tidy(out.toString(), title)
        val text = paragraphs.joinToString("\n\n")
        if (text.length < 40) throw PageProblem("Kanti found no text on this page. Some pages show their text only in a browser. You can select it there and share it.", false)
        return Reading(title.ifEmpty { host }, host, text)
    }

    private fun title(doc: Document): String {
        val card = doc.select("meta[property=og:title]").attr("content").trim()
        val site = doc.select("meta[property=og:site_name]").attr("content").trim()
        val given = if (card.isEmpty() || card.equals(site, true)) doc.title().trim() else card
        val heads = doc.select("h1").map { it.text().trim() }.filter { it.isNotEmpty() }
        // "Hash table - Wikipedia": the heading of the page says it without the name of the site.
        return (heads.firstOrNull { given.startsWith(it, true) } ?: heads.singleOrNull()?.takeIf { it.length < 160 && given.isEmpty() } ?: given).trim()
    }

    private fun share(e: Element, all: Element) = e.text().length.toDouble() / maxOf(1, all.text().length)

    /** The element that holds most of the running text and little else. */
    private fun root(body: Element): Element {
        val marked = body.select("article,[role=article],main,[role=main],[itemprop=articleBody],#mw-content-text")
        val best = HashMap<Element, Double>()
        for (p in body.select("p,pre,blockquote,td,li")) {
            val own = p.text()
            if (own.length < 40) continue
            val links = p.select("a").sumOf { it.text().length }.toDouble() / own.length
            val score = (1 + own.count { it == ',' } + minOf(own.length / 100.0, 4.0)) * (1 - links) * if (p.tagName() == "li") 0.4 else 1.0
            var up = p.parent(); var part = 1.0
            repeat(4) { up?.let { u -> best.merge(u, score * part, Double::plus); part *= 0.6; up = u.parent() } }
        }
        val top = best.maxByOrNull { (e, s) -> s * (1 - links(e)) }?.key
        // An element that is marked as the article wins when it holds nearly all of the best text.
        val named = marked.filter { top == null || it == top || top in it.select("*") || share(it, body) > 0.5 }.minByOrNull { it.text().length }
        return when {
            named != null && named.text().length > 200 -> named
            top == null -> body
            else -> generateSequence(top) { it.parent() }.take(3).last { it == top || (it.tagName() != "body" && links(it) < 0.35) }
        }
    }

    private fun links(e: Element) = e.select("a").sumOf { it.text().length }.toDouble() / maxOf(1, e.text().length)

    /** Text with a break after every block, so that old pages made of <br> and tables are read in order too. */
    private fun write(node: Node, out: StringBuilder) {
        for (child in node.childNodes()) when (child) {
            is TextNode -> {
                val t = child.wholeText.replace(Regex("\\s+"), " ")
                if (t.isNotBlank() || (out.isNotEmpty() && !out.last().isWhitespace())) out.append(if (out.isEmpty() || out.last().isWhitespace()) t.trimStart() else t)
            }
            is Element -> {
                val tag = child.tagName()
                when {
                    tag == "br" -> out.append('\n')
                    tag == "pre" -> { gap(out); out.append(child.wholeText().trim()); gap(out) }
                    tag == "img" || tag == "head" -> {}
                    tag == "sup" && child.text().matches(Regex("""\[?\w{1,3}]?""")) && child.select("a").isNotEmpty() -> {}
                    tag == "li" && share(child, child) * links(child) > 0.95 && child.text().length < 60 && (child.parent()?.let { links(it) } ?: 0.0) > 0.9 && child.siblingElements().size > 3 -> {}
                    child.isBlock || tag in BLOCKS.split(',') -> { gap(out); write(child, out); gap(out) }
                    else -> write(child, out)
                }
            }
        }
    }
    private fun gap(out: StringBuilder) { while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1); if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append(if (out.endsWith("\n")) "\n" else "\n\n") }

    private fun tidy(raw: String, title: String): List<String> {
        val out = ArrayList<String>()
        for (part in raw.split(Regex("\n\\s*\n"))) {
            val lines = part.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            // A lone break inside a paragraph is only a new line of the same text.
            val p = lines.joinToString(" ").trim()
            if (p.none { it.isLetterOrDigit() }) continue
            if (p.lowercase().trimEnd(':', '.') in END_PARTS && out.size > 4) break
            if (out.size < 4 && p.equals(title, true)) continue
            out += p
        }
        // Dates, names and "12 minute read" above the first paragraph, and what is left of menus below the last one.
        fun scrap(p: String) = p.length < 60 && p.last() !in ".!?:)\u2026\u201D\""
        val first = out.indexOfFirst { it.length > 90 }
        val from = if (first in 1..12) (0..first).first { !scrap(out[it]) } else 0
        var to = out.size
        while (to > first + 1 && to > 1 && out.size > 8 && scrap(out[to - 1]) && out.size - to < 12) to--
        return out.subList(from, to)
    }
}
