package com.kantiai.voice

import org.junit.Assert.*
import org.junit.Test

class BookTextTest {
    @Test fun markupIsNeverLoaded() {
        val s = "<html><head><title>hidden</title></head><p>What &amp; why?</p><script>alert('hidden')</script><a href='https://example.org'>Here.</a></html>"
        assertEquals("What & why?\nHere.", textChunks(s.byteInputStream(), "html").single())
    }
    @Test fun shortEnglishIsNotRejected() {
        Language.check("The people of the village gathered in the square.")
        Language.check("A Paris café.")
    }
    @Test fun languageFallback() {
        for (s in listOf("Este es un libro en español para los niños.", "Le livre de la vie est une histoire dans la ville.", "这是中文。", "Das ist ein Buch und es ist schön.")) {
            assertEquals(Reason.LANGUAGE, assertThrows(BookError::class.java) { Language.check(s) }.reason)
        }
    }
    @Test fun streaming() {
        val reader = ("A very long sentence. ".repeat(50000)).byteInputStream()
        val first = textChunks(reader, "txt").first()
        assertTrue(first.endsWith('.'))
        assertTrue(first.length <= 16384)
        assertTrue(reader.available() > 1_000_000)
    }
    @Test fun boundedWords() {
        val raw = "a".repeat(16383) + "\uD83D\uDE80" + "b".repeat(50000)
        val parts = textChunks(raw.byteInputStream(), "txt").toList()
        assertTrue(parts.none { it.last().isHighSurrogate() })
        assertEquals(raw, parts.joinToString(""))
    }
    @Test fun skipsEmptyPagesBothWays() {
        val fake = object : Volume {
            override val count = 4
            override val kind = "Page"
            override val title = "Four"
            override fun block(at: Position) = if (at.block > 0) null else if (at.unit in 1..2) "" else "The page is ${at.unit}."
            override fun close() {}
        }
        Book(fake, "test").use {
            assertEquals(3, it.find(Position(0, 1))!!.at.unit)
            assertEquals(0, it.find(Position(3, -1), true)!!.at.unit)
            assertNull(it.find(Position(3, 1)))
            assertNull(it.find(Position(0, -1), true))
        }
    }
    @Test fun figureLabelsStayOutOfTheLeftParagraph() {
        val points = listOf(Glyph(120f, 119f, 50f, 10f, "Abstract"), Glyph(330f, 120f, 55f, 8f, "Figure")) +
            (0..4).flatMap {
                val y = 130f + 15f * it
                listOf(Glyph(50f, y, 220f, 10f, "Left$it."), Glyph(315f, y, 220f, 10f, "Right$it."))
            }
        val s = PdfLayout(points, 600f, 800f).prose(emptyList())
        assertTrue(s, s.indexOf("Figure") > s.indexOf("Left4"))
        assertTrue(s, s.indexOf("Figure") < s.indexOf("Right0"))
    }

    @Test fun columns() {
        val points = (0..4).flatMap {
            val y = 130f + 15f * it
            listOf(Glyph(50f, y, 220f, 10f, "Left$it."), Glyph(315f, y, 220f, 10f, "Right$it."))
        }
        val s = PdfLayout(points, 600f, 800f).prose(emptyList())
        assertTrue(s, s.indexOf("Right0") > s.indexOf("Left4"))
        assertTrue(s, s.endsWith("Right4."))
    }
    @Test fun loadOnlyNecessaryNeighbours() {
        fun page(head: String?) = PdfLayout(
            listOfNotNull(head?.let { Glyph(50f, 44f, 120f, 10f, it) }, Glyph(50f, 120f, 165f, 10f, "Story.")),
            600f, 800f
        )
        var decoded = 0
        val neighbours = sequence {
            decoded++
            yield(page("Left"))
            decoded++
            yield(page("Right"))
        }.asIterable()
        assertEquals("Story.", page(null).prose(neighbours))
        assertEquals(0, decoded)
        assertEquals("Story.", page("Left").prose(neighbours))
        assertEquals(1, decoded)
        assertEquals("Story.", page("Right").prose(neighbours))
        assertEquals(3, decoded)
    }

    @Test fun removeMarginsJoinLigaturesAndHyphens() {
        fun page(n: Int) = PdfLayout(listOf(
            Glyph(50f, 42f, 200f, 10f, "Journal $n"),
            Glyph(50f, 125f, 240f, 10f, "The oﬃce was extraor-"),
            Glyph(50f, 140f, 180f, 10f, "dinary."),
            Glyph(282f, 755f, 20f, 10f, "Page $n of 20")
        ), 600f, 800f)
        assertEquals("The office was extraordinary.", page(1).prose(listOf(page(2))))
    }
}
