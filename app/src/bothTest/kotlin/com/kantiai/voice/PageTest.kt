package com.kantiai.voice

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PageTest {
    private val long = "This is a sentence of the story that is long enough to count, and it goes on for a while. ".repeat(4).trim()
    private fun read(html: String) = Page.article(Jsoup.parse(html, "https://example.com/a"), "example.com")

    @Test fun article() {
        val r = read("""<html><head><title>A walk - Site</title><style>p{}</style></head><body><nav><a href=/>Home</a> <a href=/b>More</a></nav><header><h1>A walk</h1></header>
            <article><p>By Someone</p><p>$long</p><script>alert(1)</script><h2>Day two</h2><p>$long <a href=x>a link</a><sup><a href=#1>[1]</a></sup>.</p><ul><li>Bread</li><li>Water</li></ul>
            <div class="share-buttons">Share this on everything</div><figure><img src=x><figcaption>A caption</figcaption></figure></article>
            <div class="comments"><p>$long First!</p></div><footer>All rights reserved</footer></body></html>""")
        assertEquals("A walk", r.title)
        assertTrue(r.text, r.text.startsWith("This is a sentence"))
        for (x in listOf("Day two", "a link.", "Bread\n\nWater")) assertTrue(x, x in r.text)
        for (x in listOf("Home", "alert", "Share this", "caption", "First!", "rights", "[1]", "By Someone")) assertFalse(x, x in r.text)
    }
    @Test fun oldPage() {
        val r = read("<html><title>Old</title><body><table><tr><td><font size=2>$long<br><br>Second part. $long<br>of it</font></td></tr></table></body></html>")
        assertEquals(2, r.text.split("\n\n").size)
        assertTrue(r.text.endsWith("while. of it"))
    }
    @Test fun nothingToRead() {
        try { read("<html><title>App</title><body><div id=root></div><script>go()</script></body></html>"); fail() } catch (e: PageProblem) { assertFalse(e.again) }
    }
    @Test fun badMarkup() { assertTrue("story" in read("<p>$long<p>$long<div><b><i>x</p></b></div><table><p>").text) }

    @Test fun links() {
        assertEquals("https://example.com/a", Page.linkIn("https://example.com/a"))
        assertEquals("https://example.com/a", Page.linkIn("A fine title\nhttps://example.com/a"))
        assertNull(Page.linkIn("No link here."))
        assertNull(Page.linkIn("$long https://example.com/a"))
        assertNull(Page.linkIn("https://a.com https://b.com"))
    }
    @Test fun linksWithBrackets() {
        val wiki = "https://en.wikipedia.org/wiki/"
        for (x in listOf("Mercury_(planet)", "Dune_(novel)", "Python_(programming_language)", "Mercury_%28planet%29", "A_(b_(c))", "Earth")) {
            assertEquals(wiki + x, Page.linkIn(wiki + x))
            assertEquals(wiki + x, Page.linkIn("A fine title\n$wiki$x"))
            assertEquals(listOf(wiki + x), Page.linksIn("Read this ($wiki$x)."))
            assertNull(Page.linkIn("Read this ($wiki$x)."))
            assertEquals(listOf(wiki + x), Page.linksIn("Read this [$wiki$x]!"))
            assertNull(Page.linkIn("Read this [$wiki$x]!"))
        }
        assertEquals("https://example.com/a", Page.linkIn("https://example.com/a),"))
    }
    @Test fun onlyWebPages() {
        for (x in listOf("file:///data/data/com.kantiai.voice/files/a", "content://x/y", "ftp://example.com/", "javascript:alert(1)")) {
            assertNull(Page.linkIn(x))
            try { Page.load(x); fail(x) } catch (e: PageProblem) {
                assertEquals("This is not a link to a web page.", e.message)
                assertFalse(e.again)
            }
        }
    }
}
