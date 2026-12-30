package com.kantiai.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareTest {
    private val link = "https://example.org/notes"

    @Test fun wordsBefore() = assertNull(Page.linkIn("Meet me after class. Details at $link"))
    @Test fun wordsAround() = assertNull(Page.linkIn("Read $link before our next meeting."))
    @Test fun wordsAfter() = assertNull(Page.linkIn("Please keep this note. $link Thanks!"))
    @Test fun browserShares() {
        assertEquals(link, Page.linkIn(link))
        assertEquals(link, Page.linkIn("Lecture notes\n$link"))
        assertEquals(link, Page.linkIn("  Lecture notes\r\n  $link  "))
    }
    @Test fun repeatedLinkIsStillANote() = assertNull(Page.linkIn("$link\n$link"))
    @Test fun severalLinesAreNotATitle() = assertNull(Page.linkIn("Hello.\nHere are my notes.\n$link"))
    @Test fun noPage() {
        for (text in listOf("", " ", "Plain text", "content://example.org", "https://", "https://?bad"))
            assertNull(Page.linkIn(text))
    }
    @Test fun selectionsNeverOfferOrLoadPages() {
        for (text in listOf(link, "Title\n$link", "Read $link", "", "Find $link or https://example.org/news")) {
            val input = Incoming.selected(text)
            assertEquals(text, input.text)
            assertEquals(emptyList<String>(), input.links)
            assertNull(input.page)
        }
    }

    @Test fun pagesAreSeparateChoices() {
        val other = "https://example.org/news"
        val note = "See ($link), $other and $link."
        val input = Incoming.shared(note, "Our plans")
        assertNull(input.page)
        assertEquals(listOf(link, other), input.links)
        val page = input.choose(other)
        assertEquals(other, page.page)
        assertEquals(input, page.words())
    }

    @Test fun titleAndAddressCanBeReadAsText() {
        val text = "Our plans\n$link"
        val input = Incoming.shared(text, null)
        assertEquals(link, input.page)
        assertEquals(text, input.words().text)
        assertNull(input.words().page)
    }

    @Test fun longNotesAndPunctuation() {
        val note = "Hello ".repeat(16660) + link + ")".repeat(100000)
        val input = Incoming.shared(note, "x".repeat(100000))
        assertEquals(note, input.text)
        assertEquals(listOf(link), input.links)
        assertNull(input.page)
        assertEquals(160, input.subject?.length)
    }
    @Test fun onlyOfferWebLinks() {
        val note = "See file:///a content://x javascript:alert(1) https://user@example.org https://?bad $link"
        assertEquals(listOf(link), Page.linksIn(note))
    }
    @Test fun aLongAddressStillFollowsTheEntryRoute() {
        val address = (link + "?q=").padEnd(100000, 'a')
        val selected = Incoming.selected(address)
        assertNull(selected.page)
        assertEquals(address, selected.text)
        val share = Incoming.shared(address, null)
        assertEquals(address, share.page)
        assertEquals(listOf(address), share.links)
        val note = Incoming.shared("Read $address later.", null)
        assertNull(note.page)
        assertEquals(address, note.links.single())
    }

    @Test fun readAddressesAsLocalText() {
        assertEquals(link, Incoming.shared(link, null).spokenText)
        val note = Incoming.shared("Bring tea. See $link", null)
        assertEquals(note.text, note.spokenText)
        assertEquals(link, note.choose(link).spokenText)
        assertEquals(note.text, note.choose(link).words().spokenText)
    }

    @Test fun adjacentLinksAreNotOnePage() {
        val other = "https://example.org/news"
        for (separator in listOf(",", ";", " ", "\n", "\u00a0")) {
            val input = Incoming.shared(link + separator + other, null)
            assertNull(input.page)
            assertEquals(listOf(link, other), input.links)
        }
    }
}
