package io.github.dandidev.sshc.text

/**
 * What one character of a text is: a surrogate pair, such as most emoji, is one character in two chars, and half a
 * pair counts as one on its own.
 */
public object Characters {
    /** Returns how many characters [text] holds. */
    public fun count(text: CharSequence): Int {
        var count = 0
        var index = 0
        while (index < text.length) {
            index = endAt(text, index)
            count++
        }
        return count
    }

    /** Returns the index past the character that starts at [start] of [text]. */
    public fun endAt(text: CharSequence, start: Int): Int =
        if (text[start].isHighSurrogate() && start + 1 < text.length && text[start + 1].isLowSurrogate()) start + 2
        else start + 1

    /** Whether [text] ends in the first half of a pair, as a cut by length can leave it. */
    public fun isCutAtEnd(text: CharSequence): Boolean = text.isNotEmpty() && text[text.length - 1].isHighSurrogate()
}
