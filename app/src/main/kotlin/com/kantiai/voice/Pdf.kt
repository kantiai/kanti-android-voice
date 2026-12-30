package com.kantiai.voice

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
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
        val page = layout(i)
        val neighbours = listOf(i - 1, i + 1, if (i < 2) i + 2 else i - 2)
            .filter { it in 0 until count }.map(::layout)
        return page.prose(neighbours)
    }

    override fun close() = doc.close()

    companion object {
        fun open(context: Context, file: File, fallback: String): Pdf {
            PDFBoxResourceLoader.init(context.applicationContext)
            val memory = MemoryUsageSetting.setupMixed(4L shl 20, 64L shl 20).setTempDir(context.cacheDir)
            val doc = try {
                PDDocument.load(file, memory)
            } catch (e: InvalidPasswordException) { throw BookError(Reason.LOCKED) }
            try { return Pdf(doc, fallback) } catch (e: Throwable) { doc.close(); throw e }
        }
    }
}
