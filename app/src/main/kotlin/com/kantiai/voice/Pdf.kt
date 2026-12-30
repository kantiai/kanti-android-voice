package com.kantiai.voice

import android.content.Context
import com.kantiai.voice.text.Script
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File

/** Direct access to a single page. getText(document) would walk the entire
 * tree for each call, even if startPage and endPage were the same. */
internal class Pdf private constructor(private val doc: PDDocument, fallback: String) : Volume {
    override val title = doc.documentInformation.title?.label()?.takeIf { it.isNotEmpty() && it != "Untitled" } ?: fallback
    override val count = doc.numberOfPages
    override val kind = "Page"
    private val cache = LinkedHashMap<Int, PdfLayout>()

    init {
        if (doc.isEncrypted) throw BookError(Reason.LOCKED)
        limit(count in 1..10000)
        checkLanguage(doc.documentCatalog.language.orEmpty())
    }

    private fun layout(n: Int): PdfLayout {
        cache[n]?.let { return it }
        val page = doc.getPage(n)
        val box = page.cropBox
        val glyphs = ArrayList<Glyph>()
        if (page.hasContents()) {
            object : PDFTextStripper() {
                private var chars = 0
                private var operations = 0
                private val started = System.nanoTime()

                override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
                    if (++operations % 256 == 0) limit(operations < 300000 && System.nanoTime() - started < 8_000_000_000L)
                    super.processOperator(operator, operands)
                }

                init {
                    startPage = 0
                    endPage = 0
                    setShouldSeparateByBeads(false)
                }

                override fun processTextPosition(t: TextPosition) {
                    val text = t.unicode ?: return
                    chars += text.length
                    limit(chars <= 48000 && glyphs.size < 40000)
                    if (t.dir == 0f && t.xDirAdj.isFinite() && t.yDirAdj.isFinite()) {
                        glyphs += Glyph(t.xDirAdj, t.yDirAdj, t.widthDirAdj, t.heightDir.coerceIn(4f, 70f), text)
                    }
                }

                override fun writePage() = Unit
            }.processPage(page)
        }
        if (cache.size >= 5) cache.remove(cache.keys.first())
        return PdfLayout(glyphs, box.width, box.height).also { cache[n] = it }
    }

    override fun block(at: Position): String? {
        if (at.block != 0) return null
        val i = at.unit
        val text = prose(i)
        if (text.isEmpty()) return text
        // Join a split word at a page turn too. The suffix is spoken on
        // the earlier page and removed on the next, even on a direct seek.
        val suffix = if (i > 0 && text.first().isLowerCase() && prose(i - 1).endsWith('-'))
            text.takeWhile { it.isLetter() } else ""
        val next = if (i + 1 < count && text.endsWith('-') && text.getOrNull(text.lastIndex - 1)?.isLetter() == true)
            prose(i + 1).takeIf { it.firstOrNull()?.isLowerCase() == true }?.takeWhile { it.isLetter() }.orEmpty() else ""
        val body = text.removePrefix(suffix).trimStart()
        return if (next.isEmpty()) body else body.dropLast(1) + next
    }

    private fun prose(i: Int): String {
        val page = layout(i)
        // Most pages have no running text, or a header shared with the
        // adjacent page. Decode a third page only for alternating headers.
        val neighbours = listOf(i - 1, i + 1, if (i < 2) i + 2 else i - 2)
            .filter { it in 0 until count }
        return page.prose(neighbours.asSequence().map(::layout).asIterable())
    }

    override fun close() = doc.close()

    companion object {
        // Pay the first class loads for page traversal, font metrics and speech
        // rules on the picker worker. No user file, audio or disk cache needed.
        fun warm(context: Context) {
            PDFBoxResourceLoader.init(context.applicationContext)
            com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA.getWidth(65)
            PDDocument().use { doc ->
                doc.addPage(PDPage())
                PDFTextStripper().getText(doc)
            }
            Script("One.").lines(0)
        }

        fun open(context: Context, file: File, fallback: String): Pdf {
            PDFBoxResourceLoader.init(context.applicationContext)
            val memory = MemoryUsageSetting.setupMixed(4L shl 20, 64L shl 20).setTempDir(context.cacheDir)
            val doc = try {
                // Avoid repeated file seeks for small text PDFs. Larger books
                // stay file-backed and both loaders use the same scratch limit.
                if (file.length() <= 1024L * 1024)
                    PDDocument.load(file.readBytes(), "", null, null, memory)
                else PDDocument.load(file, memory)
            } catch (e: InvalidPasswordException) { throw BookError(Reason.LOCKED) }
            try { return Pdf(doc, fallback) } catch (e: Throwable) { doc.close(); throw e }
        }
    }
}
