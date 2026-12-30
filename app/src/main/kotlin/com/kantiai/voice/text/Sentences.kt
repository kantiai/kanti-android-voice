package com.kantiai.voice.text

/** What follows a sentence, which decides how long the voice waits. */
enum class Break { SENTENCE, ITEM, PARAGRAPH, HEADING }

/** A sentence as a place in the text, so that a reader can show where the voice is. [end] is exclusive. */
data class Sentence(val start: Int, val end: Int, val after: Break)

object Sentences {
    /** Abbreviations that are followed by a name or a number, so their dot never ends a sentence. */
    private val OPEN = ("mr mrs ms dr prof mt ft gen col lt capt maj cpl sgt adm gov sen rep rev hon pres messrs mme mlle vs v nos vol vols " +
        "fig figs eq sec ch pp p e.g i.e cf ca c approx viz ed eds trans dept univ b d est").split(' ').toSet()
    /** Abbreviations that may also end one. A new sentence starts only at a word that often starts one. */
    private val EITHER = "st al jr sr inc ltd co corp etc u.s u.k u.n e.u a.m p.m b.c a.d ph.d m.d d.c jan feb mar apr jun jul aug sept sep oct nov dec mon tue wed thu fri sat sun ave rd blvd bros".split(' ').toSet()
    private val STARTERS = ("the a an he she it we they you i this that these those there here in on at by for from with as if when while after before but and or so yet " +
        "his her its our their my your what who why how where not no however although because since during many most some all one another then today now").split(' ').toSet()
    private const val CLOSERS = "\"'\u201D\u2019)]\u00BB"
    private const val OPENERS = "\"'\u201C\u2018([\u00AB\u00BF\u00A1"
    private val BULLET = Regex("""^\s*(?:[-*\u2022\u2023\u25E6\u25AA\u25CF\u2013\u2014]\s+|\(?\d{1,3}[.)]\s+|\(?[a-zA-Z][.)]\s+)""")
    private val MARK_ONLY = Regex("""^\s*(?:[-*\u2022\u2023\u25E6\u25AA\u25CF]\s+)""")
    private val RULE = Regex("""^[\s*_=~\-\u2013\u2014.#]*$""")

    fun of(text: String): List<Sentence> {
        val out = ArrayList<Sentence>()
        for ((from, to) in blocks(text)) block(text, from, to, out)
        return out
    }

    /** Paragraphs, headings and list items. A line that was only folded to fit a page joins the next one. */
    private fun blocks(text: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var from = -1; var to = -1; var previous = 0
        var at = 0
        while (at <= text.length) {
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            val line = text.substring(at, end).trimEnd()
            val short = line.trim().length
            if (line.isBlank() || RULE.matches(line)) {
                if (from >= 0) out += from to to
                from = -1
            } else {
                val folded = from >= 0 && previous in 45..100 && !BULLET.containsMatchIn(line) && !(text[to - 1] in ".!?:" && line.trimStart().first().isUpperCase() && previous < 60)
                if (from >= 0 && !folded) { out += from to to; from = -1 }
                if (from < 0) from = at
                to = at + line.length
                previous = short
            }
            at = end + 1
        }
        if (from >= 0) out += from to to
        return out
    }

    private fun block(text: String, from: Int, to: Int, out: MutableList<Sentence>) {
        var start = from
        MARK_ONLY.find(text.substring(from, minOf(to, from + 12)))?.let { start += it.value.length }
        while (start < to && text[start].isWhitespace()) start++
        val item = BULLET.containsMatchIn(text.substring(from, minOf(to, from + 12)))
        val first = out.size
        var skip = if (item) BULLET.find(text.substring(from, minOf(to, from + 12)))!!.value.length + from else from
        var i = start
        while (i < to) {
            val c = text[i]
            if ((c == '.' || c == '!' || c == '?' || c == '\u2026') && i >= skip) {
                var e = i + 1
                while (e < to && text[e] in ".!?\u2026") e++
                val marks = text.substring(i, e)
                while (e < to && (text[e] in CLOSERS || (text[e] == '[' && note(text, e, to) > e))) e = if (text[e] == '[') note(text, e, to) else e + 1
                if (e >= to || (text[e].isWhitespace() && ends(text, start, i, marks, e, to))) {
                    add(text, start, minOf(e, to), Break.SENTENCE, out)
                    while (e < to && text[e].isWhitespace()) e++
                    start = e
                }
                i = maxOf(e, i + 1)
            } else i++
        }
        if (start < to) add(text, start, to, Break.SENTENCE, out)
        if (out.size == first) return
        val last = out.last()
        val open = text[last.end - 1] !in ".!?\u2026:;,$CLOSERS]"
        out[out.lastIndex] = last.copy(after = when {
            item -> Break.ITEM
            open && out.size - first == 1 && last.end - last.start < 90 -> Break.HEADING
            else -> Break.PARAGRAPH
        })
    }

    /** "[12]" behind a full stop belongs to the sentence before it. */
    private fun note(text: String, at: Int, to: Int): Int {
        val end = (at + 1 until minOf(at + 6, to)).firstOrNull { text[it] == ']' } ?: return at
        return if (end in (at + 2)..(at + 5) && end < to && text.substring(at + 1, end).all { it.isLetterOrDigit() }) end + 1 else at
    }

    private fun ends(text: String, start: Int, dot: Int, marks: String, after: Int, to: Int): Boolean {
        var n = after
        while (n < to && text[n].isWhitespace()) n++
        while (n < to && text[n] in OPENERS) n++
        if (n >= to) return true
        val next = text[n]
        if (next.isLowerCase()) return false                       // "Really?" he asked. / wait... what
        if (marks != ".") return true
        var w = dot
        while (w > start && (text[w - 1].isLetterOrDigit() || text[w - 1] == '.')) w--
        val word = text.substring(w, dot).lowercase()
        val follow = text.substring(n, minOf(to, n + 16)).takeWhile { it.isLetter() || it == '\'' || it == '\u2019' }.lowercase()
        if (word.length == 1 && text[w].isUpperCase()) return follow in STARTERS && follow != "a" && follow != "i"      // J. Smith; "plan B. The"
        if (word == "no") return !next.isDigit()                   // "No. 5"; "No. I will not."
        if (word in OPEN) return false
        if (word in EITHER) return !next.isDigit() && follow in STARTERS
        return true
    }

    private fun add(text: String, from: Int, to: Int, after: Break, out: MutableList<Sentence>) {
        var a = from; var b = to
        while (a < b && text[a].isWhitespace()) a++
        while (b > a && text[b - 1].isWhitespace()) b--
        // Pasted text may have no punctuation for many screens. Keep layout and
        // speech normalization bounded, without dropping the rest of the passage.
        while (b - a > 1024) {
            val limit = a + 1024
            var end = (limit downTo a + 512).firstOrNull { text[it].isWhitespace() } ?: limit
            if (text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
            if ((a until end).any { text[it].isLetterOrDigit() || text[it] in "½¼¾⅓⅔" })
                out += Sentence(a, end, Break.SENTENCE)
            a = end
            while (a < b && text[a].isWhitespace()) a++
        }
        if ((a until b).any { text[it].isLetterOrDigit() || text[it] in "½¼¾⅓⅔" }) out += Sentence(a, b, after)
        else if (out.isNotEmpty() && b > a && b - out.last().start <= 1024 &&
            text.substring(out.last().end, a).isBlank() && after == Break.SENTENCE) out[out.lastIndex] = out.last().copy(end = b)
    }
}
