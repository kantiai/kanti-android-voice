package com.kantiai.voice

import com.kantiai.voice.text.Spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SpokenTest {
    private fun same(vararg pairs: Pair<String, String>) {
        val wrong = pairs.filter { (from, to) -> Spoken.words(from) != to }
        assertEquals(wrong.joinToString("\n") { it.first + " => " + it.second }, wrong.joinToString("\n") { it.first + " => " + Spoken.words(it.first) })
    }

    @Test fun years() = same(
        "In 1492 they sailed." to "In fourteen ninety two they sailed.",
        "It opened in 1905." to "It opened in nineteen oh five.",
        "The war of 1914-18." to "The war of nineteen fourteen to eighteen.",
        "The 1920s were loud." to "The nineteen twenties were loud.",
        "In the '90s it closed." to "In the nineties it closed.",
        "In 1066 he won." to "In ten sixty six he won.",
    )
    @Test fun dates() = same(
        "It began on March 3, 2024." to "It began on March third, twenty twenty four.",
        "It began on 3 March 2024." to "It began on the third of March, twenty twenty four.",
        "Due 2026-12-31." to "Due December thirty first, twenty twenty six.",
        "On Dec. 25 we rest." to "On December twenty fifth we rest.",
        "From June 3-5 it rained." to "From June third to fifth it rained.",
        "On 25/12/2025 it snowed." to "On December twenty fifth, twenty twenty five it snowed.",
    )
    @Test fun money() = same(
        "It costs \$11 a month." to "It costs eleven dollars a month.",
        "It costs \$4.99 now." to "It costs four dollars and ninety nine cents now.",
        "Sales of \$1.5 billion." to "Sales of one point five billion dollars.",
        "Only \$1." to "Only one dollar.",
        "From \u00A35-\u00A310." to "From five to ten pounds.",
        "A \$20 bill." to "A twenty dollar bill.",
        "It is \u20AC3M." to "It is three million euros.",
        "That is US\$40." to "That is forty US dollars.",
        "Just \u00A30.50." to "Just fifty pence.",
    )
    @Test fun measures() = same(
        "It is 5 km away." to "It is five kilometers away.",
        "It is 5\u00A0km away." to "It is five kilometers away.",
        "A 10-km run." to "A ten kilometer run.",
        "Go 60 mph." to "Go sixty miles per hour.",
        "It has 16 GB." to "It has sixteen gigabytes.",
        "About 25\u00B0C outside." to "About twenty five degrees Celsius outside.",
        "It was \u22123 \u00B0F." to "It was minus three degrees Fahrenheit.",
        "Turn 90\u00B0 left." to "Turn ninety degrees left.",
        "A 30 m\u00B2 room." to "A thirty square meters room.",
        "1 kg of rice." to "one kilogram of rice.",
        "It fell at 9.8 m/s\u00B2." to "It fell at nine point eight meters per second squared.",
        "Between 5\u201310 cm." to "Between five to ten centimeters.",
    )
    @Test fun numbers() = same(
        "All 1,234,567 people." to "All one million two hundred thirty four thousand five hundred sixty seven people.",
        "About 45000 seats." to "About forty five thousand seats.",
        "Add \u00BD cup." to "Add a half cup.",
        "Add 1\u00BD cups." to "Add 1 and a half cups.",
        "About 3/4 of it." to "About three quarters of it.",
        "Some 10k steps." to "Some ten thousand steps.",
        "It is 3x faster." to "It is 3 times faster.",
        "A 4 \u00D7 6 card." to "A 4 by 6 card.",
    )
    @Test fun shortForms() = same(
        "Fruit, e.g. apples, is good." to "Fruit, for example, apples, is good.",
        "He left, i.e. he quit." to "He left, that is, he quit.",
        "See fig. 3 and pp. 10-12." to "See figure 3 and pages 10-12.",
        "Mt. Fuji is near." to "Mount Fuji is near.",
        "Smith et al. found it." to "Smith and others found it.",
        "Open 24/7." to "Open twenty four seven.",
    )
    @Test fun links() = same(
        "See https://www.kantiai.com/small?x=1 now." to "See kantiai dot com now.",
        "Write to desk@kantiai.com." to "Write to desk at kantiai dot com.",
        "Open README.md first." to "Open README dot md first.",
        "Node.js is here." to "Node dot js is here.",
    )
    @Test fun letters() = same(
        "The caf\u00E9 of Bj\u00F6rk \u201Cthe na\u00EFve\u201D." to "The cafe of Bjork the naive.",
        "THE LONG WAY HOME" to "The long way home",
        "It\u2019s Ada\u2019s." to "It's Ada's.",
        "C# and F# are languages." to "C sharp and F sharp are languages.",
    )
    @Test fun pauses() = same(
        "He came\u2014at last\u2014home." to "He came, at last, home.",
        "It (the dog) ran." to "It, the dog, ran.",
        "The end [12] came." to "The end came.",
        "Wait ... what?" to "Wait, what?",
        "***" to "",
        "\uD83D\uDE00\uD83D\uDE00" to "",
    )
    @Test fun telephone() = same("Call 555-123-4567 today." to "Call 555-123-4567 today.")

    /** The engine reads plain ASCII. Nothing a person can share may crash this or send anything else to it. */
    @Test fun anything() {
        val r = Random(7)
        val bits = listOf("\u00E9", "\u4F60\u597D", "\uD83D\uDE00", "$", "\u20B9", "12", "1999", "-", "\u2013", "\u2014", ".", ",", "...", "/", "km", "\u00B0", "C", "(", ")", "[", "]", "{", "}", "\"", "'", "\\", "%", "&", "#", "@", "a.b", " ", " ", " ",
            "the", "NASA", "Mr.", "e.g.", "https://", "www.", "\u00BD", "\u00B2", "\u0000", "\n", "\t", "\u00A0", "\uE000", "\uFEFF", "\u0301", "9999999999999999999999", "0", "00", "1,000", "3.", ".5", "x", "May", "3rd", "\u0627", "|", "~", "<", ">", "=", "+", "*", "_", "p.m.", "\uD83D")
        repeat(4000) {
            val s = (1..r.nextInt(1, 14)).joinToString("") { bits[r.nextInt(bits.size)] }
            val w = try { Spoken.words(s) } catch (e: Exception) { throw AssertionError("Crash on: " + s.map { c -> "\\u%04X".format(c.code) }, e) }
            assertTrue("Not plain: $s => $w", w.all { c -> c.code in 32..126 })
        }
    }
}
