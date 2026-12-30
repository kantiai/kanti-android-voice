package com.kantiai.voice

/** Keep the original words available when reading an individual address aloud. */
@ConsistentCopyVisibility
internal data class Incoming private constructor(
    val text: String,
    val subject: String?,
    val selection: Boolean,
    val links: List<String>,
    val page: String?
) {
    val spokenText get() = page ?: text

    fun choose(link: String): Incoming {
        require(link in links)
        return copy(page = link)
    }

    fun words() = copy(page = null)

    companion object {
        // A selection never enters the page detector, even when it is just an address.
        fun selected(text: String) = Incoming(text.trim(), null, true, emptyList(), null)

        fun shared(text: String, subject: String?): Incoming {
            val words = text.trim()
            return Incoming(words, subject?.trim()?.take(160), false, Page.linksIn(words), Page.linkIn(words))
        }
    }
}
