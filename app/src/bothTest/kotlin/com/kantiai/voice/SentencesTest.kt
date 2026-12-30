package com.kantiai.voice

import com.kantiai.voice.text.Break
import com.kantiai.voice.text.Script
import com.kantiai.voice.text.Sentences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencesTest {
    private fun split(text: String) = Sentences.of(text).map { text.substring(it.start, it.end) }
    private fun whole(text: String) = assertEquals(listOf(text), split(text))
    private fun parts(vararg s: String) = assertEquals(s.toList(), split(s.joinToString(" ")))

    @Test fun plain() = parts("One.", "Two!", "Three?", "Four")
    @Test fun titles() { whole("Mr. Holmes met Dr. Watson and Mrs. Hudson."); whole("J. R. R. Tolkien wrote it."); whole("Prof. Lee said no.") }
    @Test fun shortForms() { whole("Bring fruit, e.g. apples, i.e. what you like."); whole("See fig. 3 and vol. 2, p. 14."); whole("Paul et al. Smith wrote it."); whole("It is at 5 Main St. Springfield.") }
    @Test fun shortFormsAtTheEnd() = parts("He lives in the U.S.", "She lives in Peru.", "It opens at 9 a.m.", "The door is red.", "He works at Acme Inc.", "They make glue.")
    @Test fun numbers() { whole("Pi is 3.14 and v2.0.1 is out."); parts("It cost \$3.50.", "That is cheap."); parts("She was born in 1990.", "He was not."); whole("No. 5 is alive.") }
    @Test fun quotes() { whole("\u201CReally?\u201D he asked."); parts("\u201CReally.\u201D", "She left."); parts("He said \"Go!\"", "\"Now?\"", "Yes.") }
    @Test fun dots() { whole("Wait... what is it?"); parts("Wait...", "What is it?") }
    @Test fun notes() = parts("It was found.[12]", "It was lost.")

    @Test fun blocks() {
        val text = "The first part\n\nHello there. This is it.\n\n- One thing\n- Two things.\n\n1. Step one\n2. Step two\n\n* * *\n\nThe end."
        assertEquals(listOf("The first part" to Break.HEADING, "Hello there." to Break.SENTENCE, "This is it." to Break.PARAGRAPH, "One thing" to Break.ITEM, "Two things." to Break.ITEM,
            "1. Step one" to Break.ITEM, "2. Step two" to Break.ITEM, "The end." to Break.PARAGRAPH), Sentences.of(text).map { text.substring(it.start, it.end) to it.after })
    }
    @Test fun foldedLines() = assertEquals(1, split("To Sherlock Holmes she is always the woman. I have seldom heard\nhim mention her under any other name.").drop(1).size)

    @Test fun lines() {
        val long = "There was a long road that went over the hills and through the woods until it came to a river where nobody had ever been and nothing had ever been seen by anyone who came back to tell of it, " +
            "and there it stopped, because the river was wide and deep and there was no bridge."
        val lines = Script(long).lines(0)
        assertTrue(lines.size > 1)
        assertTrue(lines.all { it.say.length <= Script.LONG + 1 })
        assertEquals(long.filter { it.isLetter() }, lines.joinToString("") { it.say }.filter { it.isLetter() })
        assertTrue(Script(long).lines(0, 60).first().say.length <= 90)
        assertTrue(Script("x".repeat(5000)).lines(0).all { it.say.length <= Script.LONG + 1 })
        assertEquals(emptyList<Any>(), Script("*** --- ***\n\n\u4F60\u597D").let { s -> s.sentences.indices.flatMap { s.lines(it) } })
    }

    @Test fun longPunctuationHasNothingToRead() {
        assertTrue(Sentences.of("!".repeat(100000)).isEmpty())
    }

    @Test fun longSelection() {
        val words = "This is a very long email ".repeat(4000).take(100000)
        val script = Script(words)
        assertTrue(script.sentences.all { it.end - it.start <= 1024 })
        assertEquals(words.trim(), split(words).joinToString(" "))
        assertTrue(script.lines(0).first().say.startsWith("This is a very long email"))
        val unbroken = "a".repeat(1023) + "🌱" + "b".repeat(98975)
        val pieces = split(unbroken)
        assertEquals(unbroken, pieces.joinToString(""))
        assertTrue(pieces.none { it.last().isHighSurrogate() })
    }

    @Test fun bookHeadings() {
        val s = Script("I. A SCANDAL IN BOHEMIA\n\nII.\n\nI. Smith heard a gibe.")
        assertEquals("one, A scandal in bohemia.", s.lines(0).single().say)
        assertEquals("Section two.", s.lines(1).single().say)
        assertEquals("I. Smith heard a jibe.", s.lines(2).single().say)
        assertEquals("So did I.", Script("So did I.").lines(0).single().say)
    }

    @Test fun book() {
        val text = javaClass.classLoader!!.getResourceAsStream("book.txt")?.reader()?.readText() ?: bookFromPhone()
        val s = Script(text)
        var last = 0
        for (x in s.sentences) { assertTrue(x.start >= last && x.end > x.start && x.end <= text.length); last = x.end }
        // Every letter of the book is inside a sentence and is said once.
        assertEquals(text.count { it.isLetter() }, s.sentences.sumOf { x -> text.substring(x.start, x.end).count { it.isLetter() } })
        val lines = s.sentences.indices.flatMap { s.lines(it) }
        assertTrue(lines.all { it.say.length <= Script.LONG + 1 && it.pause < 400 })
        assertEquals(371, s.sentences.size)
    }
    private fun bookFromPhone(): String {
        val r = Class.forName("androidx.test.platform.app.InstrumentationRegistry").getMethod("getInstrumentation").invoke(null)
        val c = r.javaClass.getMethod("getContext").invoke(r)
        val a = c.javaClass.getMethod("getAssets").invoke(c)
        return (a.javaClass.getMethod("open", String::class.java).invoke(a, "book.txt") as java.io.InputStream).reader().readText()
    }
}
