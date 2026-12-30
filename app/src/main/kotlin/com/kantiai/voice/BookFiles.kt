package com.kantiai.voice

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A share grant may expire the moment the sender closes. Spool bytes to
 * private storage once, keeping only the last file. Never use a supplied
 * filename as a path. A content digest works across different providers. */
internal class BookFiles(private val app: Context) {
    private val folder = File(app.filesDir, "books")
    private val last = File(folder, "last")
    private val places = app.getSharedPreferences("places", Context.MODE_PRIVATE)
    private val max = 96L * 1024 * 1024

    data class Item(val id: String, val name: String, val format: String)
    data class Opened(val item: Item, val book: Book, val section: Section, val sentence: Int, val finished: Boolean)

    fun saved(): Item? {
        if (!last.exists()) return null
        val json = JSONObject(last.readText())
        val key = json.getString("id")
        require(key.matches(Regex("[a-f0-9]{64}")))
        return Item(key, json.getString("name"), json.getString("format"))
    }

    fun keep(item: Item?) {
        if (item == null) last.delete()
        else {
            val next = File(folder, "next")
            next.writeText(JSONObject().put("id", item.id).put("name", item.name).put("format", item.format).toString())
            if (!next.renameTo(last)) throw IOException("Could not remember the book")
        }
        discardOthers(item)
    }

    fun discardOthers(item: Item?) {
        folder.listFiles()?.filter { it.name != "last" && it.name != item?.id }?.forEach {
            if (!it.delete()) Log.w("Kanti", "Could not remove previous book")
        }
    }

    fun mark(id: String, at: Position, index: Int, finished: Boolean) {
        places.edit().putString(id, "${at.unit} ${at.block} $index $finished").apply()
    }

    fun copy(uri: Uri?, mime: String?, cancelled: () -> Boolean): Item {
        if (uri?.scheme != "content" || uri.authority.isNullOrEmpty()) throw BookError(Reason.ACCESS)
        val resolver = app.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
            }
        }.getOrNull()?.label()?.ifEmpty { null } ?: uri.lastPathSegment?.substringAfterLast('/')?.label().orEmpty()
        val type = mime ?: runCatching { resolver.getType(uri) }.getOrNull()
        folder.mkdirs()
        val part = File(folder, "incoming")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val stream = resolver.openInputStream(uri) ?: throw BookError(Reason.ACCESS)
            stream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        if (cancelled()) throw IOException("Cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        limit(total <= max)
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                    }
                    if (total == 0L) throw BookError(Reason.EMPTY)
                }
            }
            val id = buildString(64) {
                val hex = "0123456789abcdef"
                for (byte in digest.digest()) {
                    val value = byte.toInt() and 255
                    append(hex[value ushr 4])
                    append(hex[value and 15])
                }
            }
            val first = ByteArray(8)
            part.inputStream().use { it.read(first) }
            val magic = String(first, Charsets.ISO_8859_1)
            val ext = name.substringAfterLast('.', "").lowercase()
            val format = when {
                magic.startsWith("%PDF-") -> "pdf"
                magic.startsWith("PK\u0003\u0004") -> "epub"
                type in listOf("application/pdf", "application/epub+zip") || ext in listOf("pdf", "epub") -> throw BookError(Reason.DAMAGED)
                type in listOf("text/html", "application/xhtml+xml") || ext in listOf("htm", "html", "xhtml") -> "html"
                type in listOf("text/markdown", "text/x-markdown") || ext in listOf("md", "markdown") -> "md"
                else -> "txt"
            }
            val dest = File(folder, id)
            if (!dest.exists() && !part.renameTo(dest)) throw IOException("Could not cache book")
            return Item(id, name.substringBeforeLast('.').ifBlank { "Book" }, format)
        } finally { part.delete() }
    }

    fun open(item: Item, restoring: Boolean, cancelled: () -> Boolean): Opened {
        val file = File(folder, item.id)
        val source = when (item.format) {
            "epub" -> Epub.open(file, item.name)
            "pdf" -> Pdf.open(app, file, item.name)
            else -> Plain(file, item.name, item.format)
        }
        val book = Book(source, item.id)
        try {
            val place = places.getString(item.id, null)?.split(' ')
            val done = place?.getOrNull(3) == "true"
            val resume = place != null && (!done || restoring)
            val start = if (resume) Position(place!![0].toInt(), place[1].toInt()) else Position(0)
            val first = (if (!resume && source is Epub && source.start >= 0) book.chapter(source.start, cancelled)
                else book.find(start, cancelled = cancelled))
                ?: throw BookError(if (source is Pdf) Reason.SCAN else Reason.NO_TEXT)
            val index = if (resume) place!![2].toInt().coerceIn(0, first.script.sentences.lastIndex) else 0
            return Opened(item, book, first, index, restoring && done)
        } catch (e: Throwable) {
            book.close()
            throw e
        }
    }
}
