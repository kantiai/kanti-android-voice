package com.kantiai.voice.text

/** Numbers as English words, the way people read them in a book. */
internal object Numbers {
    private val ones = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
        "sixteen seventeen eighteen nineteen").split(' ')
    private val tens = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val scales = listOf("", " thousand", " million", " billion", " trillion", " quadrillion")

    fun digits(s: String): String = s.filter { it.isDigit() }.map { ones[it - '0'] }.joinToString(" ")

    /** 0 to 999,999,999,999,999,999. */
    fun cardinal(n: Long): String {
        if (n < 0) return "minus " + cardinal(-n)
        if (n < 1000) return small(n.toInt())
        val groups = generateSequence(n) { it / 1000 }.takeWhile { it > 0 }.map { (it % 1000).toInt() }.toList()
        if (groups.size > scales.size) return digits(n.toString())
        return groups.indices.reversed().filter { groups[it] != 0 }.joinToString(" ") { small(groups[it]) + scales[it] }
    }

    private fun small(n: Int): String = when {
        n < 20 -> ones[n]
        n < 100 -> tens[n / 10] + if (n % 10 > 0) " " + ones[n % 10] else ""
        else -> ones[n / 100] + " hundred" + if (n % 100 > 0) " " + small(n % 100) else ""
    }

    /** "12,345.60" becomes "twelve thousand three hundred forty five point six zero". */
    fun decimal(s: String): String {
        val plain = s.replace(",", "")
        val whole = plain.substringBefore('.')
        val part = plain.substringAfter('.', "")
        val head = whole.toLongOrNull()?.takeIf { whole.length < 19 }?.let(::cardinal) ?: digits(whole)
        return if (part.isEmpty()) head else "$head point ${digits(part)}"
    }

    fun ordinal(n: Long): String {
        val words = cardinal(n)
        val last = words.substringAfterLast(' ')
        val changed = when (last) {
            "one" -> "first"; "two" -> "second"; "three" -> "third"; "five" -> "fifth"; "eight" -> "eighth"
            "nine" -> "ninth"; "twelve" -> "twelfth"
            else -> if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        }
        return words.dropLast(last.length) + changed
    }

    /** 1066 "ten sixty six", 1805 "eighteen oh five", 1900 "nineteen hundred", 2005 "two thousand five", 2026 "twenty twenty six". */
    fun year(y: Int): String = when {
        y < 1000 || y > 2099 || y in 2000..2009 || y == 1000 -> cardinal(y.toLong())
        y % 100 == 0 -> small(y / 100) + " hundred"
        y % 100 < 10 -> small(y / 100) + " oh " + ones[y % 100]
        else -> small(y / 100) + " " + small(y % 100)
    }

    /** The 1850s, the '90s, the 1900s. */
    fun decade(y: Int): String {
        val words = year(y)
        return if (words.endsWith("y")) words.dropLast(1) + "ies" else words + "s"
    }
}
