package io.github.dandidev.sshc.terminal

/** The colors a terminal shows text in. */
public enum class TextColor {
    RED, GREEN, YELLOW, BLUE, MAGENTA, CYAN, ORANGE, PINK,
}

/** A null [color] is the terminal's own. */
public data class Span(val text: String, val color: TextColor? = null)

/** A line with colors but no terminal codes: only the [Terminal] turns colors into codes. */
public class StyledText(public val spans: List<Span>) {
    public constructor(vararg spans: Span) : this(spans.toList())

    /** The text without its colors. */
    public val plain: String get() = spans.joinToString("") { it.text }

    override fun equals(other: Any?): Boolean = other is StyledText && other.spans == spans

    override fun hashCode(): Int = spans.hashCode()

    override fun toString(): String = spans.toString()
}
