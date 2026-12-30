package com.kantiai.voice

import android.content.Intent
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The external fixtures stay out of both APKs. Supply a read-only test
 * provider with the corpus as the "books" instrumentation argument. */
class BookDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val root: String get() {
        val provider = InstrumentationRegistry.getArguments().getString("books")
        assumeTrue(provider != null)
        return provider!!
    }

    private fun log(s: String) = Log.i("BookTest", s)
    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun until(ms: Long = 12000, check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            var ok = false
            main { ok = check() }
            if (ok) return
            Thread.sleep(50)
        }
        fail("Timed out in ${Reader.state}, ${Reader.location()} sentence ${Reader.index}")
    }
    private fun uri(file: String) = Uri.parse("$root/$file")
    private fun open(file: String, send: Boolean = false) {
        val u = uri(file)
        val type = app.contentResolver.getType(u)!!
        val intent = Intent(app, ReadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (send) intent.setAction(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, u)
            .putExtra(Intent.EXTRA_TEXT, "Ignore this caption")
        else intent.setAction(Intent.ACTION_VIEW).setDataAndType(u, type)
        val before = Reader.request
        app.startActivity(intent)
        until { Reader.request != before && (Reader.state == Reader.State.Ready || Reader.state is Reader.State.Failed) }
        log("$file ${Reader.state} ${Reader.location()} ${Reader.reading?.title}")
    }

    @Test fun filters() {
        for (mime in listOf("application/pdf", "application/epub+zip", "text/plain", "text/markdown", "text/html", "text/x-markdown", "application/xhtml+xml")) {
            for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_VIEW)) {
                val i = Intent(action).setPackage(app.packageName)
                if (action == Intent.ACTION_VIEW) i.setDataAndType(Uri.parse("content://documents/sample"), mime)
                else i.type = mime
                assertEquals("$action $mime", 1, app.packageManager.queryIntentActivities(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).size)
            }
        }
    }

    @Test fun filesAndErrors() {
        for ((name, msg) in listOf(
            "Password.pdf" to R.string.protected_book, "Scan.pdf" to R.string.scan,
            "Broken.pdf" to R.string.damaged_book, "Zero.txt" to R.string.empty_book,
            "Broken.epub" to R.string.damaged_book, "Spanish.txt" to R.string.not_english,
            "Oversize.epub" to R.string.large_book, "Traversal.epub" to R.string.damaged_book
        )) {
            open(name)
            assertEquals(name, app.getString(msg), (Reader.state as? Reader.State.Failed)?.message)
            assertFalse(Reader.playing)
        }
    }

    @Test fun allFormatsAndBookmarks() {
        open("Story.txt", true)
        assertTrue(Reader.playing)
        main { Reader.pause(); Reader.next(); Reader.next() }
        assertEquals(2, Reader.index)
        open("Note.md")
        assertTrue(Reader.reading!!.text.contains("Over the waves"))
        assertFalse(Reader.reading!!.text.contains("https:"))
        open("Local.html", true)
        assertFalse(Reader.reading!!.text.contains("bad()"))
        assertTrue(Reader.reading!!.text.contains("birds"))
        open("Story.txt")
        assertEquals(2, Reader.index)
        open("Thousand.epub", true)
        assertEquals(1000, Reader.book!!.source.count)
        main { Reader.pause(); Reader.seek(Position(999)) }
        until { Reader.section?.at == Position(999) }
        assertTrue(Reader.reading!!.text.contains("chapter 1000"))
        main { Reader.previous() }
        until { Reader.section?.at == Position(998) }
        main { Reader.next() }
        until { Reader.section?.at == Position(999) }
        open("Story.txt")
        open("Thousand.epub")
        assertEquals(999, Reader.section!!.at.unit)
        main { Reader.quiet() }
    }

    @Test fun publicCorpus() {
        val library = BookFiles(app)
        for (name in "Alice Pride Holmes Frankenstein Treasure Moby Peter TimeMachine WonderfulOz Dracula Persuasion Jungle Metamorphosis Mouse Yolo BERT".split(" ")) {
            val pdf = name in listOf("Mouse", "Yolo", "BERT")
            val u = uri(name + if (pdf) ".pdf" else ".epub")
            val item = library.copy(u, app.contentResolver.getType(u)) { false }
            val result = library.open(item, false) { false }
            result.book.use { b ->
                val middle = b.find(Position(b.source.count / 2))!!
                log("$name ${b.source.title.take(75)} count=${b.source.count} first=${result.section.at} mid=${middle.at} text=${middle.script.text.take(90)}")
                assertTrue(middle.script.text.length > 15)
                if (pdf) {
                    val text = b.find(Position(0))!!.script.text
                    log("$name first page: ${text.take(1100)}")
                    assertTrue(text.length > 400)
                }
            }
            if (library.saved()?.id != item.id) File(app.filesDir, "books/${item.id}").delete()
        }
    }

    @Test fun previewUriIsNotAnAttachedFile() {
        val text = "A note about the garden at https://example.org/garden"
        val share = Intent(app, ReadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        share.clipData = android.content.ClipData.newRawUri("Preview", Uri.parse("content://preview/thumbnail"))
        val before = Reader.request
        app.startActivity(share)
        until { Reader.request != before && Reader.state == Reader.State.Ready }
        assertFalse(Reader.fileRequest)
        assertEquals(text, Reader.reading!!.text)
        assertNull(Reader.input!!.page)
        main { Reader.quiet() }
    }

    @Test fun sharedNoteKeepsBookAndPosition() {
        // Story.txt belongs to allFormatsAndBookmarks and starts at sentence zero.
        open("Columns.pdf", true)
        main { Reader.pause(); Reader.next(); Reader.next() }
        val title = Reader.reading!!.title
        val index = Reader.index
        val id = Reader.book!!.id
        val note = "Tomorrow we meet at the pier. See https://example.org/one and https://example.org/two"
        main { Reader.open(note, null, false) }
        until { Reader.state == Reader.State.Ready && Reader.book == null }
        assertEquals(note, Reader.reading!!.text)
        assertNull(Reader.input!!.page)
        assertEquals(2, Reader.input!!.links.size)
        assertEquals(title, Reader.continueTitle)
        assertEquals(id, BookFiles(app).saved()!!.id)
        main { Reader.continueReading() }
        until { Reader.state == Reader.State.Ready && Reader.book?.id == id && Reader.playing }
        main { Reader.pause() }
        assertEquals(index, Reader.index)
        assertNull(Reader.input)
        assertEquals(title, Reader.reading!!.title)
    }

    @Test fun twoColumns() {
        open("Columns.pdf")
        main { Reader.pause() }
        val text = Reader.script!!.text
        assertTrue(text.startsWith("The sea was still. An extraordinary light"))
        assertFalse(text.contains("SUMMER AT THE LIGHTHOUSE"))
        assertFalse(text.contains("Page 1"))
        val left = text.indexOf("She waited for the boat.")
        val right = text.indexOf("Across the bay")
        log("Column boundary left=$left right=$right")
        assertTrue(left >= 0 && right > left)
        assertTrue(text.endsWith("He opened his bag."))
    }

    @Test fun threeHundredPages() {
        val before = Debug.getPss()
        var wave = 0L
        var start = 0L
        val watcher = object : Reader.Watcher {
            override fun onLevel(level: Float) {
                if (level > 0 && wave == 0L) wave = SystemClock.elapsedRealtime() - start
            }
        }
        main { Reader.attach(app); Reader.watch(watcher) }
        try {
            start = SystemClock.elapsedRealtime()
            open("Lantern.pdf")
            until { wave > 0 }
            assertEquals(300, Reader.book!!.source.count)
            log("300 pages, first nonzero level $wave ms, PSS $before to ${Debug.getPss()} KiB")
            until { Reader.index >= 2 }
            main { Reader.pause() }
            val sentence = Reader.index
            val saved = BookFiles(app)
            val place = saved.open(saved.saved()!!, true) { false }
            place.book.use {
                assertEquals(sentence, place.sentence)
                assertEquals(Reader.section!!.at, place.section.at)
                assertEquals(Reader.script!!.text, place.section.script.text)
            }
            log("Restored sentence $sentence. AudioTrack underruns=${Reader.underruns}")
        } finally { main { Reader.unwatch(watcher); Reader.quiet() } }
    }

    @Test fun longPdf() {
        val start = SystemClock.elapsedRealtime()
        val baseline = Debug.getPss()
        var wave = 0L
        val watcher = object : Reader.Watcher {
            override fun onLevel(level: Float) {
                if (level > 0 && wave == 0L) wave = SystemClock.elapsedRealtime() - start
            }
        }
        main { Reader.attach(app); Reader.watch(watcher) }
        try {
            open("Long.pdf", true)
            val opened = SystemClock.elapsedRealtime() - start
            until { wave > 0 }
            assertEquals(600, Reader.book!!.source.count)
            val text = Reader.script!!.text
            log("PDF opened in $opened ms, nonzero level $wave ms, before $baseline KiB PSS, after ${Debug.getPss()} KiB PSS, ${text.take(125)}")
            assertTrue(text.contains("extraordinary"))
            assertFalse(text.contains("The Long Road"))
            assertFalse(text.contains("Page 1 of"))
            main { Reader.pause() }
            val times = mutableListOf<Long>()
            for (unit in listOf(299, 599, 0, 73, 412, 100, 520, 450, 23, 311, 598, 0)) {
                val t = SystemClock.elapsedRealtime()
                main { Reader.seek(Position(unit)) }
                until { Reader.state == Reader.State.Ready && Reader.section?.at == Position(unit) }
                times.add(SystemClock.elapsedRealtime() - t)
                log("page=${unit+1} PSS=${Debug.getPss()} KiB java=${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())/1024} KiB")
                assertTrue(Reader.script!!.text.contains("Journey ${unit+1}"))
            }
            log("Seek ms $times")
            main { Reader.jump(Reader.script!!.sentences.lastIndex) }
            until(30000) { Reader.section?.at == Position(1) && Reader.index >= 1 }
            log("Long page transition, underruns=${Reader.underruns} PSS=${Debug.getPss()} KiB")
        } finally { main { Reader.unwatch(watcher); Reader.quiet() } }
    }

    @Test fun continuousTrack() {
        open("Crossing.pdf")
        until(45000) { Reader.section!!.at.unit >= 3 }
        log("Crossed three pages, underruns=${Reader.underruns}")
        main { Reader.quiet() }
    }
}
