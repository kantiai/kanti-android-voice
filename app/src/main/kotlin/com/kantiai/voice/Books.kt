package com.kantiai.voice

import com.kantiai.voice.text.Script
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale

internal class BookError(val reason: Reason) : IOException(reason.name)
internal enum class Reason { EMPTY, DAMAGED, SCAN, LOCKED, LANGUAGE, LARGE, ACCESS, NO_TEXT }
internal fun limit(ok: Boolean) { if (!ok) throw BookError(Reason.LARGE) }
internal fun checkLanguage(tag: String) {
    val lang = tag.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
    if (lang.matches(Regex("[a-z]{2,3}")) && lang !in listOf("en", "eng", "und", "mul", "zxx"))
        throw BookError(Reason.LANGUAGE)
}

// A fallback for books without a language tag. A proper noun alone is not evidence.
internal object Language {
    private val words = Regex("""[\p{L}]+""")
    private val english = "the and of is that to it for he she they in as are be my our with his her this you an there on".split(" ").toSet()
    private val other = listOf(
        "el los las una del en que de por con para es un se la como su está hay este libro español",
        "le la les des une du et est un que dans ce pour sur avec qui pas il elle au en français livre",
        "der die das und ist es zu ein eine den von nicht mit dem auf sich für im ich sie buch",
        "il lo la di gli che una della del per con non è da un sono nel come si libro italiano",
        "uma do da os das em que com para se por é de como são não um ao português livro",
        "het een van de met voor zijn niet en als hij ook dit op dat boek",
        "ini yang dan untuk dengan dari adalah buku dalam tidak pada saya",
        "ve bir bu için ile da değil çok daha olan kitap"
    ).map { it.split(" ").toSet() }

    fun check(text: String) {
        val sample = text.take(6000)
        val letters = sample.count(Char::isLetter)
        if (letters > 1 && sample.count { it.isLetter() && it.code < 0x250 } * 2 < letters)
            throw BookError(Reason.LANGUAGE)
        val tokens = words.findAll(sample.lowercase(Locale.ROOT)).map { it.value }.take(500).toList()
        val en = tokens.count { it in english }
        if (other.any { group ->
            val hits = tokens.filter { it in group }
            hits.size >= 3 && hits.size > en * 2 && hits.size * 10 >= tokens.size && hits.distinct().size >= 3
        }) throw BookError(Reason.LANGUAGE)
    }
}

internal fun String.label() = take(240).replace(Regex("""[\p{Cc}\p{Cf}\s]+"""), " ").trim()
internal data class Position(val unit: Int, val block: Int = 0)
internal data class Section(val at: Position, val script: Script)
internal interface Volume : Closeable {
    val title: String
    val kind: String
    val count: Int
    fun label(unit: Int) = "$kind ${unit + 1}"
    /** One bounded block, null past the last block of a page or chapter. */
    fun block(at: Position): String?
}

/** Only worker threads call these methods. Keep a small window for Previous and seek. */
internal class Book(val source: Volume, val id: String) : Closeable {
    private val recent = LinkedHashMap<Position, Section>()
    private var closed = false

    @Synchronized
    fun find(start: Position, backwards: Boolean = false, cancelled: () -> Boolean = { false }): Section? {
        var unit = start.unit
        var block = start.block
        while (unit in 0 until source.count && !closed && !cancelled()) {
            if (block < 0 && backwards) {
                unit--
                if (unit < 0) break
                block = 0
                while (!cancelled() && source.block(Position(unit, block + 1)) != null) block++
            }
            if (cancelled()) break
            val at = Position(unit, block)
            recent[at]?.let { return it }
            val text = source.block(at)
            if (text != null) {
                val script = Script(text)
                if (script.sentences.isNotEmpty() && text.any(Char::isLetterOrDigit)) {
                    Language.check(text)
                    if (recent.size >= 3) recent.remove(recent.keys.first())
                    return Section(at, script).also { recent[at] = it }
                }
            }
            if (backwards) block--
            else if (text == null) { unit++; block = 0 }
            else block++
        }
        return null
    }

    @Synchronized fun chapter(index: Int, cancelled: () -> Boolean): Section? {
        val epub = source as Epub
        val target = epub.toc[index]
        if (target.anchor != null) {
            // Discover offsets only in the XHTML file the reader selected.
            var block = 0
            while (!closed && !cancelled() && epub.at(target) == null) {
                if (epub.block(Position(target.unit, block++)) == null) break
            }
        }
        return find(epub.at(target) ?: Position(target.unit), cancelled = cancelled)
    }

    @Synchronized override fun close() {
        closed = true
        recent.clear()
        source.close()
    }
}

/** Sequential text can be read without a document tree. Rewind just the current
 * spine item when seeking backwards. Never readLine() on an unbounded input. */
internal abstract class TextVolume : Volume {
    private var stream: InputStream? = null
    private var chunks: Iterator<String>? = null
    private var current = Position(-1)
    private var last: String? = null
    abstract fun input(unit: Int): InputStream
    abstract val format: String
    open fun anchors(unit: Int): Set<String> = emptySet()
    open fun reached(id: String, at: Position) {}

    override fun block(at: Position): String? {
        if (at.unit != current.unit || at.block < current.block) {
            stream?.close()
            val file = input(at.unit)
            stream = file
            current = Position(at.unit, -1)
            chunks = textChunks(file, format, anchors(at.unit)) { reached(it, current) }.iterator()
        }
        while (current.block < at.block) {
            current = current.copy(block = current.block + 1)
            val iterator = chunks!!
            last = if (iterator.hasNext()) iterator.next() else null
            if (last == null) break
        }
        return last
    }

    override fun close() { stream?.close(); chunks = null }
}

internal class Plain(private val file: File, override val title: String, override val format: String) : TextVolume() {
    override val count = 1
    override val kind = "Part"
    override fun input(unit: Int) = file.inputStream()
}
