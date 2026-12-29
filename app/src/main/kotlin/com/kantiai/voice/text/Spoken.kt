package com.kantiai.voice.text

import java.text.Normalizer

/**
 * One sentence as it is written, turned into words the voice can say. The engine already reads small numbers, times, common
 * units and titles. This adds what long texts need: old years, dates, big money, links, accents, dashes, brackets and symbols.
 */
object Spoken {
    fun words(written: String): String {
        val kept = ArrayList<String>()
        var s = clean(written)
        s = links(s)
        s = PHONE.replace(s) { m -> kept += m.value; HOLD.toString() }
        s = shortForms(s)
        s = GIBE.replace(s, "jibe")
        s = BY.replace(s) { it.groupValues[1] + " by " }
        s = TIMES.replace(s, " times").replace("C#", "C sharp").replace("F#", "F sharp")
        s = UNTIL.replace(s, " to ")
        s = dates(s)
        s = money(s)
        s = measures(s)
        s = years(s)
        s = amounts(s)
        s = symbols(s)
        s = letters(s)
        s = pauses(s)
        var i = 0
        return s.map { if (it == HOLD && i < kept.size) kept[i++] else it.toString() }.joinToString("")
    }

    private const val HOLD = '\uE000'
    private val GIBE = Regex("""(?i)\bgibe(?=s?\b|d\b)""")
    private val PHONE = Regex("""(?<![\w.])(?:\+\d[\d ()-]{7,17}\d|\(\d{3}\) ?\d{3}-\d{4}|\d{3}-\d{3}-\d{4}|\d-\d{3}-\d{3}-\d{4})(?![\w-])""")

    // ---- letters and marks ----
    private val FOLD = mapOf(
        'ß' to "ss", 'æ' to "ae", 'Æ' to "Ae", 'œ' to "oe", 'Œ' to "Oe", 'ø' to "o", 'Ø' to "O", 'ł' to "l", 'Ł' to "L",
        'đ' to "d", 'Đ' to "D", 'ð' to "th", 'Ð' to "Th", 'þ' to "th", 'Þ' to "Th", 'ı' to "i", 'ħ' to "h", 'ʻ' to "", 'ʼ' to "'",
        '\u2018' to "'", '\u2019' to "'", '\u201A' to "'", '\u02BC' to "'", '\u2032' to "'", '\u201C' to "\"", '\u201D' to "\"",
        '\u201E' to "\"", '\u00AB' to "\"", '\u00BB' to "\"", '\u2010' to "-", '\u2011' to "-", '\u2012' to "\u2013", '\u2015' to "\u2014",
        '\u2212' to "-", '\u2026' to "...", '\u2044' to "/", 'µ' to "μ", '\u2126' to "Ω",
        '₀' to "0", '₁' to "1", '₂' to "2", '₃' to "3", '₄' to "4", '₅' to "5", '₆' to "6", '₇' to "7", '₈' to "8", '₉' to "9",
    )
    private val MARKS = Regex("\\p{Mn}+")
    private val HIDDEN = Regex("[\u00AD\u200B-\u200F\u202A-\u202E\u2060-\u2064\uFEFF\uFE00-\uFE0F\uE000]")
    private val NOTES = Regex("""\[(?:\d{1,3}|[a-z]|note \d+|nb \d+|citation needed|edit|update|sic)]""", RegexOption.IGNORE_CASE)

    private fun clean(raw: String): String {
        val plain = HIDDEN.replace(raw, "")
        val out = StringBuilder(plain.length + 8)
        for (c in plain) out.append(if (c.isWhitespace()) " " else FOLD[c] ?: c.toString())       // also the no-break space of web pages
        // NFD takes "é" apart, so the accent can go and the letter stays.
        val base = MARKS.replace(Normalizer.normalize(out, Normalizer.Form.NFD), "")
        return NOTES.replace(base, "").replace(Regex("\\s+"), " ").trim()
    }

    // ---- links, addresses, file names ----
    private val URL = Regex("""(?:https?://|www\.)([\w.-]+[\w])(?::\d+)?(?:/[^\s"<>)\]]*[\w/=#])?/?""", RegexOption.IGNORE_CASE)
    private val MAIL = Regex("""\b([\w.+-]+)@([\w-]+(?:\.[\w-]+)+)\b""")
    private val DOTTED = Regex("""(?<![\w.])(?=[\w.-]*[A-Za-z]{2})([A-Za-z0-9_-]{2,}(?:\.[A-Za-z0-9_-]{2,})+)(?![\w])""")
    private val GLUED = Regex("""([a-z]{2,}[.!?])([A-Z][a-z]+)""")
    private val HOSTS = setOf("com", "org", "net", "io", "ai", "dev", "co", "uk", "edu", "gov", "app", "in", "de", "me", "tv", "info", "js", "py", "md", "html", "txt", "pdf", "json")

    private fun dots(s: String) = s.replace(".", " dot ").replace(Regex("[-_]"), " ")
    private fun links(s: String): String {
        var t = URL.replace(s) { m ->
            val host = m.groupValues[1].removePrefix("www.").removePrefix("en.").removePrefix("m.")
            dots(host)
        }
        t = MAIL.replace(t) { m -> dots(m.groupValues[1]) + " at " + dots(m.groupValues[2]) }
        t = GLUED.replace(t) { m ->
            if (m.groupValues[2].lowercase() in HOSTS) m.value else m.groupValues[1] + " " + m.groupValues[2]
        }
        return DOTTED.replace(t) { m ->
            if (m.value.any { it.isLetter() } && !m.value.matches(Regex("""[\d.]+[a-zA-Z]{1,3}"""))) m.value.replace(".", " dot ") else m.value
        }
    }

    // ---- short forms ----
    private fun rx(p: String) = Regex(p)
    private val SHORT: List<Pair<Regex, String>> = listOf(
        rx("""\b[Ee]\. ?g\.,?""") to "for example,",
        rx("""\b[Ii]\. ?e\.,?""") to "that is,",
        rx("""\b[Vv]iz\.""") to "namely",
        rx("""\bcf\.""") to "compare",
        rx("""\b(?:ca|c)\. ?(?=\d)""") to "around ",
        rx("""\b[Aa]pprox\.""") to "approximately",
        rx("""\bet al\b\.?""") to "and others",
        rx("""\bpp?\. ?(?=\d+ ?[–-])""") to "pages ",
        rx("""\bpp\. ?(?=\d)""") to "pages ",
        rx("""\bp\. ?(?=\d)""") to "page ",
        rx("""\b[Vv]ols?\. ?(?=[\dIVX])""") to "volume ",
        rx("""\b[Ff]igs?\. ?(?=\d)""") to "figure ",
        rx("""\b[Cc]h\. ?(?=\d)""") to "chapter ",
        rx("""\b[Ss]ec\. ?(?=\d)""") to "section ",
        rx("""\b[Ee]q\. ?(?=\d)""") to "equation ",
        rx("""\b[Nn]os\. ?(?=\d)""") to "numbers ",
        rx("""\bb\. ?(?=1\d{3}|20\d\d)""") to "born ",
        rx("""\bd\. ?(?=1\d{3}|20\d\d)""") to "died ",
        rx("""\bw/o\b""") to "without",
        rx("""\bw/ ?""") to "with ",
        rx("""\bPh\. ?D\.?""") to "PhD",
        rx("""\bMt\. (?=[A-Z])""") to "Mount ",
        rx("""\bFt\. (?=[A-Z])""") to "Fort ",
        rx("""\bGen\. (?=[A-Z])""") to "General ",
        rx("""\bCol\. (?=[A-Z])""") to "Colonel ",
        rx("""\bLt\. (?=[A-Z])""") to "Lieutenant ",
        rx("""\bCapt\. (?=[A-Z])""") to "Captain ",
        rx("""\bMaj\. (?=[A-Z])""") to "Major ",
        rx("""\bCpl\. (?=[A-Z])""") to "Corporal ",
        rx("""\bAdm\. (?=[A-Z])""") to "Admiral ",
        rx("""\bGov\. (?=[A-Z])""") to "Governor ",
        rx("""\bSen\. (?=[A-Z])""") to "Senator ",
        rx("""\bRep\. (?=[A-Z])""") to "Representative ",
        rx("""\bRev\. (?=[A-Z])""") to "Reverend ",
        rx("""\bPres\. (?=[A-Z])""") to "President ",
        rx("""\bMme\.? (?=[A-Z])""") to "Madame ",
        rx("""\bBros\.""") to "Brothers",
        rx("""\bDept\.""") to "Department",
        rx("""\bUniv\.""") to "University",
        rx("""\bCo\.(?= [a-z]|,)""") to "Company",
        rx("""\bCorp\.(?= [a-z]|,)""") to "Corporation",
        rx("""\bInc\.(?= [a-z]|,)""") to "Inc",
        rx("""\bAve\.""") to "Avenue",
        rx("""\bRd\.""") to "Road",
        rx("""\bvs?\. """) to "versus ",
        rx("""\b24/7\b""") to "twenty four seven",
        rx("""\b9/11\b""") to "nine eleven",
        rx("""\b50/50\b""") to "fifty fifty",
        rx("""\band/or\b""") to "and or",
        rx("""\b[Hh]e/[Ss]he\b""") to "he or she",
    )

    private fun shortForms(s: String): String {
        var t = s
        if (t.indexOf('.') >= 0 || t.indexOf('/') >= 0 || t.contains("et al")) {
            val stop = t.endsWith(".")
            for ((from, to) in SHORT) t = from.replace(t, to)
            if (stop && !t.endsWith(".")) t = t.trimEnd(',', ' ') + "."
        }
        return t
    }

    // ---- dates ----
    private val MONTHS = "January February March April May June July August September October November December".split(' ')
    private const val MONTH = """(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|Sept?(?:ember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)"""
    private const val YEAR = """(1\d{3}|20\d\d)"""
    private val ISO = Regex("""(?<![\d-])(1[5-9]\d\d|20\d\d)-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])(?![\d-])""")
    private val SLASHED = Regex("""(?<![\d/])(\d{1,2})/(\d{1,2})/(1[5-9]\d\d|20\d\d)(?![\d/])""")
    private val MONTH_DAY = Regex("""\b$MONTH\.? (\d{1,2})(?:st|nd|rd|th)?(?: ?[–-] ?(\d{1,2}))?(?!\d|[:.,]\d|%| ?(?:am|pm|a\.m|p\.m)\b)(?:,? $YEAR\b)?""")
    private val DAY_MONTH = Regex("""\b([Tt]he )?(\d{1,2})(?:st|nd|rd|th)?(?: ?[–-] ?(\d{1,2})(?:st|nd|rd|th)?)?(?: of)? $MONTH\b\.?(?:,? $YEAR\b)?""")
    private val SPAN = Regex("""(?<=\b(?:1\d{3}|20\d\d)) [\u2013-] (?=(?:\d{1,2} )?$MONTH\b)""")
    private fun month(m: String) = MONTHS.first { it.startsWith(m.take(3)) }
    private fun day(d: String) = Numbers.ordinal(d.toLong())
    private fun said(month: String, day: Int, year: String) = "$month ${Numbers.ordinal(day.toLong())}, ${Numbers.year(year.toInt())}"

    private fun dates(s: String): String {
        if (s.none { it.isDigit() }) return s
        var t = SPAN.replace(s, " to ")
        t = ISO.replace(t) { m -> said(MONTHS[m.groupValues[2].toInt() - 1], m.groupValues[3].toInt(), m.groupValues[1]) }
        t = SLASHED.replace(t) { m ->
            val (a, b, y) = m.destructured
            val x = a.toInt(); val z = b.toInt()
            when {                                          // only when the order of day and month is certain
                x in 13..31 && z in 1..12 -> said(MONTHS[z - 1], x, y)
                z in 13..31 && x in 1..12 -> said(MONTHS[x - 1], z, y)
                x == z && x in 1..12 -> said(MONTHS[x - 1], x, y)
                else -> "${Numbers.cardinal(x.toLong())}, ${Numbers.cardinal(z.toLong())}, ${Numbers.year(y.toInt())}"
            }
        }
        t = DAY_MONTH.replace(t) { m ->
            val (_, d, to, mo, y) = m.destructured
            if (d.toInt() !in 1..31 || (to.isNotEmpty() && to.toInt() !in 1..31)) return@replace m.value
            "the " + day(d) + (if (to.isNotEmpty()) " to the " + day(to) else "") + " of " + month(mo) +
                (if (y.isNotEmpty()) ", " + Numbers.year(y.toInt()) else "") + if (m.value.endsWith(".") && m.range.last == t.lastIndex) "." else ""
        }
        return MONTH_DAY.replace(t) { m ->
            val (mo, d, to, y) = m.destructured
            if (d.toInt() !in 1..31) return@replace m.value
            month(mo) + " " + day(d) + (if (to.isNotEmpty()) " to " + day(to) else "") + if (y.isNotEmpty()) ", " + Numbers.year(y.toInt()) else ""
        }
    }

    // ---- money ----
    private const val NUM = """\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:\.\d+)?"""
    private const val BIG = """( ?(?:k|K|mn|m|M|bn|b|B|tn|T)\b| (?:hundred|thousand|million|billion|trillion)\b)?"""
    private val COINS = mapOf("$" to Triple("dollar", "dollars", "cent"), "£" to Triple("pound", "pounds", "penny"), "€" to Triple("euro", "euros", "cent"),
        "¥" to Triple("yen", "yen", ""), "₹" to Triple("rupee", "rupees", "paisa"), "₩" to Triple("won", "won", ""), "₿" to Triple("bitcoin", "bitcoin", ""))
    private val LANDS = mapOf("US" to "US ", "A" to "Australian ", "AU" to "Australian ", "C" to "Canadian ", "CA" to "Canadian ", "HK" to "Hong Kong ", "NZ" to "New Zealand ", "S" to "Singapore ")
    private val MONEY = Regex("""(?:\b(US|AU|A|CA|C|HK|NZ|S))?([$£€¥₹₩₿]) ?($NUM)$BIG(?: ?[–-] ?[$£€¥₹]?($NUM)$BIG)?( (?:bill|note|coin)s?\b)?""")
    private fun big(w: String) = when (w.trim()) {
        "" -> ""; "k", "K" -> " thousand"; "mn", "m", "M" -> " million"; "bn", "b", "B" -> " billion"; "tn", "T" -> " trillion"
        else -> " " + w.trim()
    }

    private fun money(s: String): String {
        if (s.none { it in "$£€¥₹₩₿" }) return s
        return MONEY.replace(s) { m ->
            val (land, sign, n, b, n2, b2, bill) = m.destructured
            val coin = COINS.getValue(sign)
            val whole = n.substringBefore('.').replace(",", "")
            val part = n.substringAfter('.', "")
            val size = big(b)
            val from = when {
                n2.isNotEmpty() -> Numbers.decimal(n) + if (b.isEmpty()) "" else size
                size.isEmpty() && part.length == 2 && coin.third.isNotEmpty() -> {
                    val cents = part.toLong()
                    val small = if (coin.third == "penny") (if (cents == 1L) "penny" else "pence") else coin.third + if (cents == 1L) "" else "s"
                    val sum = if (whole.trimStart('0').isEmpty()) "" else Numbers.decimal(whole) + " " + (if (whole == "1") coin.first else coin.second)
                    return@replace when {
                        cents == 0L -> sum.ifEmpty { "zero " + coin.second }
                        sum.isEmpty() -> Numbers.cardinal(cents) + " " + small
                        else -> sum + " and " + Numbers.cardinal(cents) + " " + small
                    }
                }
                else -> Numbers.decimal(n) + size
            }
            val to = if (n2.isEmpty()) "" else " to " + Numbers.decimal(n2) + big(b2)
            val name = if (bill.isNotEmpty() || (n == "1" && size.isEmpty() && n2.isEmpty())) coin.first else coin.second
            "$from$to ${LANDS[land] ?: ""}$name$bill"
        }
    }

    // ---- measures ----
    private val UNITS = mapOf(
        "km" to "kilometer", "m" to "meter", "cm" to "centimeter", "mm" to "millimeter", "μm" to "micrometer", "nm" to "nanometer", "mi" to "mile", "ft" to "foot", "yd" to "yard",
        "kg" to "kilogram", "g" to "gram", "mg" to "milligram", "μg" to "microgram", "lb" to "pound", "lbs" to "pound", "oz" to "ounce", "t" to "ton",
        "L" to "liter", "l" to "liter", "mL" to "milliliter", "ml" to "milliliter", "cl" to "centiliter", "ha" to "hectare", "gal" to "gallon",
        "s" to "second", "sec" to "second", "ms" to "millisecond", "μs" to "microsecond", "ns" to "nanosecond", "min" to "minute", "mins" to "minute", "h" to "hour", "hr" to "hour", "hrs" to "hour",
        "Hz" to "hertz", "kHz" to "kilohertz", "MHz" to "megahertz", "GHz" to "gigahertz", "B" to "byte", "kB" to "kilobyte", "KB" to "kilobyte", "MB" to "megabyte", "GB" to "gigabyte", "TB" to "terabyte", "PB" to "petabyte",
        "kbps" to "kilobit per second", "Mbps" to "megabit per second", "Gbps" to "gigabit per second", "KiB" to "kibibyte", "MiB" to "mebibyte", "GiB" to "gibibyte",
        "W" to "watt", "kW" to "kilowatt", "MW" to "megawatt", "GW" to "gigawatt", "Wh" to "watt hour", "kWh" to "kilowatt hour", "MWh" to "megawatt hour", "V" to "volt", "mV" to "millivolt", "A" to "amp", "mA" to "milliamp", "mAh" to "milliamp hour", "Ω" to "ohm",
        "J" to "joule", "kJ" to "kilojoule", "cal" to "calorie", "kcal" to "kilocalorie", "N" to "newton", "Pa" to "pascal", "kPa" to "kilopascal", "hPa" to "hectopascal", "psi" to "PSI", "dB" to "decibel", "hp" to "horsepower",
        "mph" to "mile per hour", "kph" to "kilometer per hour", "rpm" to "RPM", "fps" to "frame per second", "bpm" to "beat per minute", "ly" to "light year",
    )
    private val SAME = setOf("hertz", "kilohertz", "megahertz", "gigahertz", "PSI", "RPM", "horsepower")
    private val UNIT_NAMES = UNITS.keys.sortedByDescending { it.length }.joinToString("|")
    private val MEASURE = Regex("""(?<![\w.,])($NUM)( ?[–-] ?(?:$NUM))?( ?(?:million|billion|thousand))?([ -]?)(sq\.? ?|cu\.? ?)?($UNIT_NAMES)([²³]|\^[23])?(?:/($UNIT_NAMES)([²³])?)?(?![\w'])""")
    private val DEGREES = Regex("""(-)?(\d+(?:\.\d+)?)(?: ?[–-] ?(\d+(?:\.\d+)?))? ?[°º](?: ?([CFK])\b)?""")

    private fun plural(name: String): String {
        if (name in SAME) return name
        val per = name.indexOf(" per ")
        if (per > 0) return plural(name.substring(0, per)) + name.substring(per)
        return if (name == "foot") "feet" else name + "s"
    }
    private fun number(n: String) = if (n.matches(Regex("(?:1[1-9]|20)\\d\\d"))) Numbers.year(n.toInt()) else Numbers.decimal(n)

    private fun measures(s: String): String {
        if (s.none { it.isDigit() }) return s
        var t = DEGREES.replace(s) { m ->
            val (minus, n, to, scale) = m.destructured
            val name = when (scale) { "C" -> " Celsius"; "F" -> " Fahrenheit"; "K" -> " kelvin"; else -> "" }
            (if (minus.isEmpty()) "" else if (m.range.first > 0 && t0(s, m.range.first)) " to " else "minus ") + Numbers.decimal(n) +
                (if (to.isEmpty()) "" else " to " + Numbers.decimal(to)) + (if (n == "1" && to.isEmpty()) " degree" else " degrees") + name + if (m.range.last < s.lastIndex && s[m.range.last + 1].isLetter()) " " else ""
        }
        t = MEASURE.replace(t) { m ->
            val g = m.groupValues
            val unit = UNITS.getValue(g[6])
            if (g[4].isEmpty() && g[6] in setOf("B", "A", "t", "J", "N", "s", "m", "V", "W", "g", "l", "h", "L") && g[8].isEmpty() && g[7].isEmpty() &&
                (g[6] in setOf("B", "A", "t", "J", "N", "s", "L") || g[1].contains(','))) return@replace m.value            // 3B, 4A: a label or a size
            if (g[4] == " " && g[6] in setOf("A", "B", "t", "J", "N") && g[7].isEmpty() && g[8].isEmpty() && g[6] != "A") return@replace m.value
            if (g[6] == "A" && g[4] == " " && t.getOrNull(m.range.last + 1) == ' ') return@replace m.value                  // "2 A levels"
            val shape = when { g[7] == "²" || g[7] == "^2" || g[5].startsWith("sq") -> "square "; g[7] == "³" || g[7] == "^3" || g[5].startsWith("cu") -> "cubic "; else -> "" }
            val one = g[4] == "-" || (g[1] == "1" && g[2].isEmpty() && g[3].isEmpty())
            val to = g[2].trim(' ', '–', '-')
            val per = if (g[8].isEmpty()) "" else " per " + UNITS.getValue(g[8]) + when (g[9]) { "²" -> " squared"; "³" -> " cubed"; else -> "" }
            number(g[1]) + (if (to.isEmpty()) "" else " to " + number(to)) + g[3] + " " + shape + (if (one) unit else plural(unit)) + per
        }
        return t
    }
    private fun t0(s: String, at: Int) = s[at - 1].isDigit()

    // ---- years ----
    private val YEARS = Regex("""(?<![\w.,$£€#/-])(1[1-9]\d\d|20\d\d) ?[–-] ?(\d{4}|\d\d)(?![\w-]|[.,]\d)""")
    private val DECADE = Regex("""(?<![\w.,])(1\d\d0|20\d0)'?s\b""")
    private val SHORT_DECADE = Regex("""'([2-9]0)s\b""")
    private val SHORT_YEAR = Regex("""(?<=\s)'(\d\d)\b(?!')""")
    private val LONE = Regex("""(?<![\w.,$£€#/:-])(1[1-9]\d\d)(?![\w/:]|[.,]\d|-\d)""")
    private val MIDDLE = Regex("""\b([Ii]n|[Bb]y|[Ff]rom|[Ss]ince|[Uu]ntil|[Bb]efore|[Aa]fter|[Oo]f|[Aa]round|[Yy]ear|AD|to|and) (10\d\d)(?![\w/:]|[.,]\d|-\d| [a-z]+s\b)""")

    private fun years(s: String): String {
        if (s.none { it.isDigit() }) return s
        var t = YEARS.replace(s) { m ->
            val (a, b) = m.destructured
            val from = a.toInt()
            val to = if (b.length == 2) from / 100 * 100 + b.toInt() else b.toInt()
            if (to <= from || to > 2099) m.value else Numbers.year(from) + " to " + if (b.length == 2 && b[0] != '0') Numbers.cardinal(b.toLong()) else Numbers.year(to)
        }
        t = DECADE.replace(t) { m -> Numbers.decade(m.groupValues[1].toInt()) }
        t = SHORT_DECADE.replace(t) { m -> Numbers.decade(m.groupValues[1].toInt()) }
        t = SHORT_YEAR.replace(t) { m -> if (m.groupValues[1][0] == '0') "oh " + Numbers.digits(m.groupValues[1].drop(1)) else Numbers.cardinal(m.groupValues[1].toLong()) }
        t = LONE.replace(t) { m -> Numbers.year(m.groupValues[1].toInt()) }
        return MIDDLE.replace(t) { m -> m.groupValues[1] + " " + Numbers.year(m.groupValues[2].toInt()) }
    }

    // ---- other numbers ----
    private val SHORT_BIG = Regex("""(?<![\w.,])($NUM)(k|K|M|bn|B)\b(?!-)""")
    private val GROUPED = Regex("""(?<![\w.,])(\d{1,3}(?:,\d{3})+)(\.\d+)?(?![\w,]\d)(st|nd|rd|th)?\b""")
    private val LONG = Regex("""(?<![\w.,/:+-])(\d{5,9})(\.\d+)?(?![\w/:]|[.,-]\d)""")
    private val CODED = Regex("""(?:\b(?:code|zip|id|ID|PIN|pin|number|no\.|No\.|ext\.?|tel\.?|phone|[A-Z]{2})|#):? ?$""")
    private val FRACTION = mapOf('½' to "a half", '¼' to "a quarter", '¾' to "three quarters", '⅓' to "a third", '⅔' to "two thirds", '⅛' to "an eighth", '⅜' to "three eighths", '⅝' to "five eighths", '⅞' to "seven eighths", '⅕' to "a fifth")
    private val SLASH_FRACTION = Regex("""(?<![\w/.])(\d{1,2})/(\d{1,2})(?![\w/.]\d|\w)""")

    private fun amounts(s: String): String {
        var t = s
        for ((c, w) in FRACTION) if (t.indexOf(c) >= 0) t = Regex("""(\d)? ?$c""").replace(t) { m -> if (m.groupValues[1].isEmpty()) " $w" else m.groupValues[1] + " and " + w }
        if (t.none { it.isDigit() }) return t
        t = SHORT_BIG.replace(t) { m ->
            val (n, b) = m.destructured
            if ((b == "K" && n in setOf("4", "8", "5", "10")) || (b == "B" && n.length < 2 && !n.contains('.'))) n + " " + b else Numbers.decimal(n) + big(b)
        }
        t = GROUPED.replace(t) { m ->
            val (n, p, th) = m.destructured
            if (th.isEmpty()) Numbers.decimal(n + p) else Numbers.ordinal(n.replace(",", "").toLong())
        }
        t = LONG.replace(t) { m -> if (CODED.containsMatchIn(t.substring(0, m.range.first))) m.value else Numbers.decimal(m.value) }
        return SLASH_FRACTION.replace(t) { m ->
            val a = m.groupValues[1].toLong(); val b = m.groupValues[2].toLong()
            when {
                a in 1..9 && b in 5..12 && b != 7L && b > a || (a in 1..9 && b in 2..4 && b > a) -> Numbers.cardinal(a) + " " + when (b) {
                    2L -> "half"; 4L -> if (a == 1L) "quarter" else "quarters"
                    else -> Numbers.ordinal(b) + if (a == 1L) "" else "s"
                }
                else -> Numbers.cardinal(a) + " out of " + Numbers.cardinal(b)
            }
        }
    }

    // ---- symbols ----
    private val TIMES = Regex("""(?<=\d)[x×](?= [a-z])""")
    private val UNTIL = Regex("""(?<=\d0s|\b[ap]\.m\.|\d ?[ap]m) ?[-–] ?(?=(?:the )?\d)""")
    private val BY = Regex("""(\d) ?× ?(?=\d)""")
    private val GREEK = ("α alpha β beta γ gamma δ delta ε epsilon ζ zeta η eta θ theta ι iota κ kappa λ lambda μ mu ν nu ξ xi ο omicron π pi ρ rho σ sigma ς sigma τ tau υ upsilon φ phi χ chi ψ psi ω omega " +
        "Α alpha Β beta Γ gamma Δ delta Θ theta Λ lambda Π pi Σ sigma Φ phi Ψ psi Ω omega").split(' ').chunked(2).associate { it[0][0] to it[1] }
    private val SIGNS = mapOf('×' to " times ", '÷' to " divided by ", '±' to " plus or minus ", '≈' to " about ", '≤' to " at most ", '≥' to " at least ", '≠' to " is not equal to ",
        '√' to " square root of ", '∞' to " infinity ", '§' to " section ", '→' to ", ", '←' to ", ", '•' to ", ", '·' to ", ", '|' to ", ", '′' to "'", '²' to " squared ", '³' to " cubed ", '°' to " degrees ")

    private fun symbols(s: String): String {
        var t = Regex("""(?<=[\w)]) ([<>]) (?=[\w(-])""").replace(s) { if (it.groupValues[1] == "<") " is less than " else " is greater than " }
        t = Regex("""(?<![\w])([<>]) ?(?=\d)""").replace(t) { if (it.groupValues[1] == "<") "less than " else "more than " }
        t = Regex("""~ ?(?=\d)""").replace(t, "about ")
        t = Regex("""(?<=[\w)]) - (?=\d+ ?=|[a-z] ?=)""").replace(t, " minus ")
        t = Regex("""(?<=[A-Za-z])/(?=[A-Za-z])""").replace(t, " ")
        // Two years, scores and page ranges the engine does not join by itself.
        t = Regex("""(?<=\d)–(?=\d)""").replace(t, "-")
        val out = StringBuilder(t.length + 16)
        for (c in t) {
            val g = GREEK[c]
            when {
                g != null -> out.append(' ').append(g).append(' ')
                c in SIGNS -> out.append(SIGNS.getValue(c))
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    // ---- letters ----
    private val CAMEL = Regex("""(?<=[a-z])(?=[A-Z][a-z])|(?<=[a-z]{2})(?=[A-Z]{2})""")
    private val NAMES = Regex("""^(?:Mc|Mac|De|Di|La|Le|Van|Von|Fitz|O)[A-Z].*""")
    private val VARIABLE = Regex("""(?<![\w'.&-])[b-hj-np-z](?![\w'.&-])""")
    private val WORD = Regex("""[A-Za-z]+(?:'[A-Za-z]+)?""")

    private fun letters(s: String): String {
        // THE WHOLE SENTENCE IN CAPITALS would be spelled out in part. Read it as ordinary words.
        val words = WORD.findAll(s).map { it.value }.toList()
        val shout = words.count { it.length > 3 } >= 2 && words.none { w -> w.any { it.isLowerCase() } }
        var t = if (shout) s.lowercase().replaceFirstChar { it.uppercase() }.replace(Regex("\\bi\\b"), "I") else s
        t = WORD.replace(t) { m ->
            val w = m.value
            if (w.length < 5 || NAMES.matches(w) || w.drop(1).none { it.isUpperCase() } || w.none { it.isLowerCase() }) w else CAMEL.replace(w, " ")
        }
        t = VARIABLE.replace(t) { it.value.uppercase() }           // x and y in a formula are letter names
        // What is left of other scripts, emoji and drawing characters has no English reading.
        return t.filter { it.code in 32..126 || it == HOLD || it == '\u2014' || it == '\u2013' }
    }

    // ---- pauses ----
    private fun pauses(s: String): String {
        var t = s.replace(Regex("""\(s\)"""), "s")
        t = Regex(""" ?(?:\u2014|--+)(?: |(?=\w|"))|(?<= )[\u2013-](?= )""").replace(t, ", ").replace("\u2014", ", ").replace('\u2013', ' ')
        t = Regex("""(?<=\w)\((?=\w)""").replace(t, " ")
        t = t.replace(Regex("""[(\[{]"""), ", ").replace(Regex("""[)\]}](?=\w)"""), " ").replace(Regex("""[)\]}]"""), ", ")
        t = t.replace(Regex("""\.{2,}(?=\s+[a-z])"""), ",").replace(Regex("""\.{2,}"""), ".")
        t = t.replace(Regex("""["*_`\\^~<>{}]"""), " ").replace(Regex("""(?<!\w)'|'(?!\w)"""), " ")
        t = t.replace(Regex("""\s+"""), " ").replace(Regex(""" (?=[,.!?;:])"""), "")
        t = t.replace(Regex("""(?:[,;:] ?)+(?=[,;:.!?])"""), "").replace(Regex("""([.!?;:])(?: ?,)+"""), "$1")
        return t.trim(' ', ',', ';', ':', '-').let { if (Regex("[A-Za-z0-9$HOLD]").containsMatchIn(it)) it else "" }
    }
}
