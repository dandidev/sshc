package io.github.dandidev.sshc.terminal

/** The colors a terminal shows text in. */
public enum class TextColor {
    RED, GREEN, YELLOW, BLUE, MAGENTA, CYAN, ORANGE, PINK,
}

/** A piece of text, in [color] or in the terminal's own color when that's null. */
public data class Span(val text: String, val color: TextColor? = null)

/**
 * A line of text with colors, but without terminal codes.
 *
 * It exists so that whoever decides what a line says never writes terminal codes: the [Terminal] alone turns
 * colors into codes.
 */
public class StyledText(public val spans: List<Span>) {
    public constructor(vararg spans: Span) : this(spans.toList())

    /** The text without its colors. */
    public val plain: String get() = spans.joinToString("") { it.text }

    override fun equals(other: Any?): Boolean = other is StyledText && other.spans == spans

    override fun hashCode(): Int = spans.hashCode()

    override fun toString(): String = spans.toString()
}
