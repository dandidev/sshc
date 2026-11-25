package io.github.dandidev.sshc.terminal

private val C0_CONTROLS = 0x00..0x1F
private val DEL_AND_C1_CONTROLS = 0x7F..0x9F // U+009B alone is a CSI
private val LINE_SEPARATORS = 0x2028..0x2029
private val BIDI_OVERRIDES = 0x202A..0x202E
private val BIDI_ISOLATES = 0x2066..0x2069

// The format characters above U+FFFF, which Kotlin gives no category for, as Unicode 15 lists them: they show as nothing.
private val FORMAT_ABOVE_BMP = listOf(
    0x110BD..0x110BD, 0x110CD..0x110CD, // Kaithi number signs
    0x13430..0x1343F, // Egyptian hieroglyph format controls
    0x1BCA0..0x1BCA3, // shorthand format controls
    0x1D173..0x1D17A, // musical symbol format controls
    0xE0001..0xE0001, 0xE0020..0xE007F, // language tag and tag characters
)
private const val FIRST_ABOVE_BMP = 0x10000
private const val SURROGATE_OFFSET = 0x10000 - (0xD800 shl 10) - 0xDC00

/**
 * The one rule for what may reach a terminal or the log, so that one person's input can't act on or fake
 * another's screen, and for what shows, so that two names can't look the same.
 */
public object DisplayText {
    /** Whether [ch] may be shown: false for control characters, line separators and bidi overrides. */
    public fun isDisplayable(ch: Char): Boolean = when (ch.code) {
        in C0_CONTROLS, in DEL_AND_C1_CONTROLS, in LINE_SEPARATORS, in BIDI_OVERRIDES, in BIDI_ISOLATES -> false
        else -> true
    }

    /**
     * Whether every character of [text] shows: none may be shown ([isDisplayable] false), none is invisible on its
     * own, such as a zero-width space, a soft hyphen, a byte order mark, a direction mark or a tag character, and none
     * is half of a surrogate pair. It judges each code point, so a character above U+FFFF counts as one.
     */
    public fun isVisible(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            val low = text.getOrNull(index + 1)
            when {
                ch.isHighSurrogate() && low != null && low.isLowSurrogate() -> {
                    if (isFormatAboveBmp((ch.code shl 10) + low.code + SURROGATE_OFFSET)) return false
                    index += 2
                }
                ch.isSurrogate() || !isDisplayable(ch) || ch.category == CharCategory.FORMAT -> return false
                else -> index++
            }
        }
        return true
    }

    private fun isFormatAboveBmp(codePoint: Int): Boolean =
        codePoint >= FIRST_ABOVE_BMP && FORMAT_ABOVE_BMP.any { codePoint in it }
}
