package io.github.dandidev.sshc.terminal

private val C0_CONTROLS = 0x00..0x1F
private val DEL_AND_C1_CONTROLS = 0x7F..0x9F // U+009B alone is a CSI
private val LINE_SEPARATORS = 0x2028..0x2029
private val BIDI_OVERRIDES = 0x202A..0x202E
private val BIDI_ISOLATES = 0x2066..0x2069

/**
 * The one rule for what may reach a terminal or the log, so that one person's input can't act on or fake
 * another's screen, and for what shows as nothing, so that two names can't look the same.
 */
public object DisplayText {
    /** Whether [ch] may be shown: false for control characters, line separators and bidi overrides. */
    public fun isDisplayable(ch: Char): Boolean = when (ch.code) {
        in C0_CONTROLS, in DEL_AND_C1_CONTROLS, in LINE_SEPARATORS, in BIDI_OVERRIDES, in BIDI_ISOLATES -> false
        else -> true
    }

    /**
     * Whether [ch] shows as nothing on its own: a format character, such as a zero-width space, a soft hyphen, a byte
     * order mark or a direction mark. It may still be displayed: in a message a zero-width joiner holds an emoji together.
     */
    public fun isInvisible(ch: Char): Boolean = ch.category == CharCategory.FORMAT
}
