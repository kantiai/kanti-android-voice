package com.kantiai.voice.text

/** One call to the voice: the words, the place of its sentence in the text, and the silence behind it in milliseconds. */
data class Line(val sentence: Int, val say: String, val pause: Int)

/** A text ready to be read: its sentences, and for each the lines the voice says one after another. */
class Script(val text: String) {
    val sentences: List<Sentence> = Sentences.of(text)

    /** Lines of sentence [i]. [first] limits the length of the first one, so that a slow phone starts to speak soon. */
    fun lines(i: Int, first: Int = LONG): List<Line> {
        val s = sentences[i]
        val written = text.substring(s.start, s.end)
        var said = Spoken.words(written)
        // A numbered heading, or a Roman numeral on a line of its own. Leave names and pronouns alone.
        if (s.start == 0 || text[s.start - 1] == '\n') {
            val number = ROMAN.indexOf(written.substringBefore('.')) + 1
            if (number > 0 && written.contains('.')) {
                val title = written.substringAfter('.')
                if (title.isEmpty() && (s.end == text.length || text[s.end] == '\n')) {
                    said = "Section ${Numbers.cardinal(number.toLong())}."
                } else if (title.startsWith(' ') && title.count { it.isUpperCase() } >= 5 && title.none { it.isLowerCase() }) {
                    said = Numbers.cardinal(number.toLong()) + ", " + Spoken.words(title)
                }
            }
        }
        if (said.isEmpty()) return emptyList()
        if (s.after == Break.ITEM) said = said.replace(Regex("""^(\d{1,3})[.)] """), "$1, ")
        if (said.last() !in ".!?") said += "."
        val parts = cut(said, first)
        return parts.mapIndexed { k, p -> Line(i, p, if (k < parts.lastIndex) CLAUSE else wait(s.after)) }
    }

    companion object {
        /** The longest line in letters. The engine takes about 16 seconds at once and this is about 11. */
        const val LONG = 170
        const val CLAUSE = 150

        fun wait(b: Break) = when (b) { Break.SENTENCE -> 280; Break.ITEM -> 310; Break.PARAGRAPH -> 340; Break.HEADING -> 350 }

        private val ROMAN = "I II III IV V VI VII VIII IX X XI XII XIII XIV XV XVI XVII XVIII XIX XX".split(' ')
        private val WEAK = Regex(""" (?:and|but|or|so|which|who|that|because|when|while|where|if|as|than|with|from|for|to|of|in) """)

        /** Cuts a long sentence where a reader would breathe: at a mark, else before a small word, else at a space. */
        fun cut(s: String, first: Int = LONG): List<String> {
            val out = ArrayList<String>()
            var rest = s
            while (rest.length > (if (out.isEmpty()) first else LONG)) {
                val room = if (out.isEmpty()) first else LONG
                val low = minOf(24, room / 2)
                val most = minOf(room, rest.length - 40)
                var at = -1
                for (i in most downTo low) if (rest[i] == ' ' && rest[i - 1] in ",;:") { at = i; break }
                // A comma close behind is better than a cut in the middle of a phrase.
                if (at < 0) for (i in most..minOf(most + most / 2, LONG, rest.length - 12)) if (rest[i] == ' ' && rest[i - 1] in ",;:") { at = i; break }
                if (at < 0 && rest.length <= LONG) break
                val reach = minOf(most + most / 2, LONG)
                if (at < 0) at = WEAK.findAll(rest.substring(0, reach)).lastOrNull { it.range.first >= reach / 3 }?.range?.first ?: -1
                if (at < 0) at = rest.lastIndexOf(' ', reach)
                if (at <= 0) at = LONG
                val head = rest.substring(0, at).trim()
                out += if (head.last().isLetterOrDigit()) "$head," else head
                rest = rest.substring(at).trim()
            }
            if (rest.isNotEmpty()) out += rest
            return out
        }
    }
}
