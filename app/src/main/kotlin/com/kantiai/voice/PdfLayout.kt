package com.kantiai.voice

import java.text.Normalizer
import kotlin.math.abs

/** Co-ordinates are in points from the top left of the displayed page. */
internal data class Glyph(val x: Float, val y: Float, val width: Float, val height: Float, val text: String)
internal data class Row(val x: Float, val right: Float, val y: Float, val height: Float, val text: String)

internal class PdfLayout(glyphs: List<Glyph>, width: Float, private val height: Float) {
    private val rows: List<Row>
    private val digits = Regex("""\d+""")
    private val folio = Regex("""(?i)^[\s|\-–]*(?:page\s*)?(?:\d{1,6}|[ivxlcdm]{1,8})(?:\s*(?:of|/)\s*\d+)?[\s|\-–]*$""")

    init {
        val lines = ArrayList<Row>()
        val sorted = glyphs.sortedBy { it.y }
        var from = 0
        while (from < sorted.size) {
            val a = sorted[from]
            var to = from + 1
            while (to < sorted.size && sorted[to].y - a.y <= (a.height * .36f).coerceIn(1.5f, 4f)) to++
            val across = sorted.subList(from, to).sortedBy { it.x }
            val text = StringBuilder()
            var left = a.x
            var right = 0f
            var high = 0f
            fun flush() {
                val raw = Normalizer.normalize(text.toString().trim(), Normalizer.Form.NFKC)
                if (raw.isNotEmpty()) lines += Row(left, right, a.y, high, raw)
                text.setLength(0)
                high = 0f
            }
            var previous: Glyph? = null
            for (g in across) {
                if (g.text.isBlank()) continue
                if (previous?.text == g.text && abs(previous.x - g.x) < .5f) continue
                previous = g
                val gap = g.x - right
                if (text.isNotEmpty() && gap > maxOf(8f, minOf(high, g.height) * 1.2f)) flush()
                if (text.isEmpty()) left = g.x
                else if (gap > maxOf(.9f, minOf(high, g.height) * .17f)) text.append(' ')
                text.append(g.text)
                right = g.x + g.width
                high = maxOf(high, g.height)
            }
            flush()
            from = to
        }
        rows = columns(lines, width)
    }

    // Find a sustained gutter, allowing the title and abstract to span both
    // columns. Short ragged lines alone do not establish a second column.
    private fun columns(lines: List<Row>, width: Float): List<Row> {
        val center = width / 2
        val left = lines.filter { it.x < width * .32f && it.right in width * .33f..center + 2f }
        val right = lines.filter { it.x in center - 2f..width * .62f && it.right > width * .68f }
        if (left.size < 3 || right.size < 3) return lines
        val cut = right.map { it.x }.sorted()[right.size / 3] - 2f
        val span = lines.filter { it.x < cut - 6f && it.right > cut + 4f }
        if (span.size > minOf(left.size, right.size)) return lines
        // Include the short heading and figure labels directly above the
        // first full line. A chart at upper right belongs after the left text.
        val top = minOf(left.first().y, right.first().y) - 36f
        val bottom = maxOf(left.last().y, right.last().y) + 16f
        val out = ArrayList<Row>()
        val delayed = ArrayList<Row>()
        for (line in lines) {
            when {
                line.y < top - 1 || line.y > bottom + 15 || (line.x < cut - 6f && line.right > cut + 4f) -> {
                    out.addAll(delayed)
                    delayed.clear()
                    out += line
                }
                line.x >= cut -> delayed += line
                else -> out += line
            }
        }
        return out + delayed
    }

    private fun margin(r: Row) = r.y < height * .115f || r.y > height * .89f
    private fun key(r: Row) = digits.replace(r.text.lowercase(), "#")
    private val running = rows.filter { margin(it) && it.text.length <= 110 }.groupBy(::key)
        .mapValues { (_, group) -> group.take(12).map { it.y } }

    fun prose(neighbours: Iterable<PdfLayout>): String {
        val out = StringBuilder()
        var previous: Row? = null
        for (r in rows) {
            if (margin(r)) {
                if (folio.matches(r.text)) continue
                if (r.text.length <= 110 && neighbours.any { page ->
                    page.running[key(r)].orEmpty().any { abs(it - r.y) < 4 }
                }) continue
            }
            val p = previous
            if (p != null) {
                val joined = out.length >= 2 && out.last() in "-\u00ad\u2010" &&
                    out[out.length - 2].isLetter() && r.text.first().isLowerCase() && abs(p.y - r.y) > 1
                when {
                    joined -> out.setLength(out.length - 1)
                    r.y - p.y > 2.25f * maxOf(p.height, r.height) ||
                        abs(p.height - r.height) > 2.8f || (p.text.endsWith('.') && r.x > p.x + 8) -> out.append('\n')
                    else -> out.append(' ')
                }
            }
            out.append(r.text)
            previous = r
        }
        return out.toString().replace("\u00ad", "")
    }
}
