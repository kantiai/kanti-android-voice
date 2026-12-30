package com.kantiai.voice

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubTest {
    @get:Rule val temp = TemporaryFolder()

    private fun make(language: String = "en", name: String = "../pages/Chapter%20", many: Int = 2,
                     extra: String? = null): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            add("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/package.opf"/></rootfiles></container>""")
            val list = (1..many).joinToString("") { """<item id="p$it" href="$name$it.xhtml"/>""" }
            val ids = (many downTo 1).joinToString("") { """<itemref idref="p$it"/>""" }
            add("OEBPS/package.opf", """<package><metadata><dc:title>The River</dc:title><dc:language>$language</dc:language></metadata>
                <manifest>$list<item id="toc" properties="nav" href="toc.xhtml"/></manifest><spine>$ids</spine></package>""")
            add("OEBPS/toc.xhtml", """<nav><a href="../pages/Chapter%202.xhtml#start">The harbour</a></nav>""")
            for (i in 1..many) add("pages/Chapter $i.xhtml", """<html><body><p>The river is wide. This is part $i.</p></body></html>""")
            if (extra != null) add(extra, "do not extract")
        }
        return file
    }

    @Test fun spineAndTitle() {
        Epub.open(make(), "other").use {
            assertEquals("The River", it.title)
            assertEquals("The harbour", it.label(0))
            assertEquals("The river is wide. This is part 2.", it.block(Position(0)))
            assertNull(it.block(Position(0, 1)))
            assertEquals("The river is wide. This is part 1.", it.block(Position(1)))
        }
    }
    @Test fun thousandChapters() {
        Book(Epub.open(make(many = 1000), ""), "key").use {
            assertEquals(1000, it.source.count)
            for (u in listOf(0, 499, 999, 1, 700)) assertTrue(it.find(Position(u))!!.script.text.endsWith("part ${1000-u}."))
        }
    }
    @Test fun nonEnglish() {
        assertEquals(Reason.LANGUAGE, assertThrows(BookError::class.java) { Epub.open(make("es-MX"), "") }.reason)
    }
    @Test fun noArchiveEscape() {
        for (href in listOf("../../evil", "https://example.com/", "/file", "../%2e%2e/page"))
            assertThrows(IllegalArgumentException::class.java) { Epub.open(make(name = href), "") }
        assertThrows(IllegalArgumentException::class.java) { Epub.open(make(extra = "../evil"), "") }
    }
    @Test fun broken() {
        assertThrows(Exception::class.java) { Epub.open(temp.newFile(), "") }
    }

    @Test fun corpus() {
        // Optional external public-domain fixtures. No book is bundled with the application.
        val root = System.getenv("KANTI_CORPUS") ?: return
        val inputs = File(root).listFiles()!!.filter { it.extension == "epub" && it.nameWithoutExtension !in setOf("Broken","Oversize","Traversal","Thousand") }
        assertTrue(inputs.size >= 10)
        for (f in inputs) Book(Epub.open(f, "book"), "key").use { book ->
            val first = book.find(Position(0))
            assertNotNull(f.name, first)
            assertTrue(book.source.title != "book")
            val middle = book.find(Position(book.source.count / 2))
            assertNotNull(f.name, middle)
            val epub = book.source as Epub
            if (f.name == "Pride.epub") {
                assertTrue(epub.toc.size >= 61)
                val fourth = epub.toc.indexOfFirst { it.title == "CHAPTER IV." }
                val s = book.chapter(fourth) { false }!!
                assertTrue(s.script.text.take(160), s.script.text.take(160).contains("CHAPTER IV."))
                assertEquals(fourth, epub.chapter(s.at))
            }
            if (f.name == "Alice.epub") {
                val opening = book.chapter(epub.start) { false }!!
                assertTrue(opening.script.text.take(180), "Rabbit-Hole" in opening.script.text.take(180))
            }
            println("${f.name}  ${epub.count} sections, ${epub.toc.size} destinations, start ${epub.start}  ${epub.title}  first ${first!!.at.unit}  middle ${middle!!.at.unit}")
        }
    }
}
