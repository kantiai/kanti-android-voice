package com.kantiai.voice

import org.jsoup.parser.Parser
import java.io.InputStream
import java.io.Reader
import java.io.PushbackInputStream

private val elementId = Regex("""(?i)(?:^|\s)(?:id|name)\s*=\s*["']([^"']+)["']""")
private val blocks = setOf("p", "br", "div", "li", "tr", "section", "blockquote", "hr", "article", "h1", "h2", "h3", "h4", "h5", "h6")
private val silent = setOf("head", "script", "style", "svg", "math", "template", "noscript", "iframe")
private val mdLinks = Regex("""!?\[([^\]\n]{0,500})]\([^\n)]{0,2048}\)""")
private val mdMarks = Regex("""(?m)^\s{0,3}(?:#{1,6}|>)\s+|[*`_]{1,3}""")

private fun decoded(input: InputStream): Reader {
    val p = PushbackInputStream(input, 2)
    val a = p.read()
    val b = p.read()
    return when {
        a == 255 && b == 254 -> p.bufferedReader(Charsets.UTF_16LE)
        a == 254 && b == 255 -> p.bufferedReader(Charsets.UTF_16BE)
        else -> {
            if (b >= 0) p.unread(b)
            if (a >= 0) p.unread(a)
            p.bufferedReader(Charsets.UTF_8)
        }
    }
}

/** Read only visible characters. No WebView, URL resolution, XML entities or
 * external resources. Preserve skip state even across a very long script. */
internal fun textChunks(
    input: InputStream, format: String, anchors: Set<String> = emptySet(),
    reached: (String) -> Unit = {}
): Sequence<String> = sequence {
    val reader = decoded(input)
    val html = format == "html"
    val out = StringBuilder()
    var hidden: String? = null
    var fence = false
    var first = true
    fun clean(): String {
        val raw = out.toString()
        out.setLength(0)
        if (raw.count { it == '\u0000' || it == '\uFFFD' } > raw.length / 20) throw BookError(Reason.DAMAGED)
        return when {
            html -> Parser.unescapeEntities(raw, false)
            format == "md" -> mdMarks.replace(mdLinks.replace(raw, "$1"), "")
            else -> raw
        }.replace("\u00ad", "").replace('\u00a0', ' ').trim()
    }

    while (true) {
        val value = reader.read()
        if (value < 0) break
        val c = value.toChar()
        if (c == '\uFEFF' || c == '\r') continue
        if (html && c == '<') {
            val tag = StringBuilder()
            var quote = ' '
            var comment = false
            var prev = ' '
            var before = ' '
            while (true) {
                val x = reader.read()
                if (x == -1) break
                val t = x.toChar()
                if (comment) {
                    if (t == '>' && prev == '-' && before == '-') break
                } else if (quote != ' ') {
                    if (quote == t) quote = ' '
                } else if (t == '>') break
                else if (t == '"' || t == '\'') quote = t
                if (tag.length < 2048) tag.append(t)
                if (tag.length == 3 && tag.toString() == "!--") comment = true
                before = prev
                prev = t
            }
            val raw = tag.toString().trim().lowercase()
            val name = raw.removePrefix("/").takeWhile { it.isLetterOrDigit() }.lowercase()
            if (hidden != null) {
                if (raw.startsWith("/") && name == hidden) hidden = null
                continue
            }
            if (name in silent && !raw.startsWith("/") && !raw.endsWith("/")) hidden = name
            if (name == "html") Regex("""\blang\s*=\s*["']?([a-z-]+)""").find(raw)?.let { checkLanguage(it.groupValues[1]) }
            if (anchors.isNotEmpty() && !raw.startsWith("/") && ("id" in raw || "name" in raw)) {
                val id = elementId.find(tag)?.groupValues?.get(1)
                if (id != null && id in anchors) {
                    if (out.isNotBlank()) {
                        val previous = clean()
                        if (previous.isNotBlank()) { yield(previous); first = false }
                    }
                    reached(id)
                }
            }
            if (name in blocks && out.lastOrNull() != '\n') out.append('\n')
            if (name == "td") out.append(' ')
        } else if (hidden == null) {
            if (html && c.isWhitespace()) {
                if (out.lastOrNull()?.isWhitespace() == false) out.append(' ')
            } else out.append(c)
        }
        if (format == "md" && c == '\n') {
            val start = out.lastIndexOf("\n", out.length - 2) + 1
            if (out.substring(start).trimStart().startsWith("```")) {
                fence = !fence
                out.setLength(start)
            } else if (fence) out.setLength(start)
        }
        if (out.length >= 16384 || (out.length >= 15000 && c.isWhitespace()) || (out.length >= 12000 && (out.last() == '\n' ||
                (out.last() == ' ' && out[out.length - 2] in ".?!")))) {
            if (out.last().isHighSurrogate()) continue
            val text = clean()
            if (text.isNotBlank()) { yield(text); first = false }
        }
    }
    val tail = clean()
    if (first || tail.isNotBlank()) yield(tail)
}
