package io.github.dandidev.sshc.terminal.internal

// How text is laid out on an ANSI terminal: the codes, wrapping, and writing above the line being typed.

internal const val CRLF = "\r\n"

/** The code that erases the current line, and the prompt on it. */
internal const val CLEAR_LINE = "\r\u001b[K"

internal const val RESET = "\u001b[0m"

private const val INDEX = "\u001bD" // one line down, scrolling at the bottom; keeps the column
private const val SAVE_CURSOR = "\u001b7"
private const val RESTORE_CURSOR = "\u001b8"
private const val CSI = "\u001b["
private const val ESC = '\u001b'
private const val SPACE = ' '

/**
 * The query for the terminal's width: the cursor goes far right, reports where it is, and goes back. The answer
 * arrives as if typed.
 */
internal const val CURSOR_POSITION_QUERY = "\u001b7\u001b[999C\u001b[6n\u001b8"

/**
 * Breaks [text] into lines of at most [columns], between words where it can. Terminal codes take no column and
 * every other character one, which is wrong only for wide ones.
 */
internal fun wrapToWidth(text: String, columns: Int): List<String> {
    val lines = mutableListOf<String>()
    val line = StringBuilder()
    var width = 0
    var lastSpace = -1
    var index = 0
    while (index < text.length) {
        val ch = text[index]
        if (ch == ESC) { // copied whole, it takes no column
            val end = terminalCodeEnd(text, index)
            line.append(text, index, end)
            index = end
            continue
        }
        if (width == columns) {
            when {
                ch == SPACE -> { // the break swallows it
                    lines += line.toString()
                    line.clear()
                    width = 0
                    lastSpace = -1
                    index++
                    continue
                }
                lastSpace >= 0 -> {
                    lines += line.substring(0, lastSpace)
                    val rest = line.substring(lastSpace + 1)
                    line.clear().append(rest)
                    width = visibleLengthOf(rest)
                }
                else -> {
                    lines += line.toString()
                    line.clear()
                    width = 0
                }
            }
            lastSpace = -1
        }
        if (ch == SPACE) lastSpace = line.length
        val end = characterEnd(text, index)
        line.append(text, index, end)
        width++
        index = end
    }
    lines += line.toString()
    return lines
}

// Past the final letter of a terminal code that starts at [start].
private fun terminalCodeEnd(text: String, start: Int): Int {
    var end = start + 1
    if (end < text.length && text[end] == '[') end++
    while (end < text.length && !text[end].isLetter()) end++
    return minOf(end + 1, text.length)
}

// Past the character at [start]: a surrogate pair, such as most emoji, is one character in two chars.
private fun characterEnd(text: String, start: Int): Int =
    if (text[start].isHighSurrogate() && start + 1 < text.length && text[start + 1].isLowSurrogate()) start + 2 else start + 1

private fun visibleLengthOf(text: String): Int {
    var length = 0
    var index = 0
    while (index < text.length) {
        if (text[index] == ESC) {
            index = terminalCodeEnd(text, index)
        } else {
            length++
            index = characterEnd(text, index)
        }
    }
    return length
}

/**
 * Returns the codes that write [lines] above the typed line, which the client's terminal holds, so it moves down
 * instead of being redrawn. A line wider than the screen wraps over it.
 */
internal fun insertAboveTypedLine(lines: List<String>): String {
    val count = lines.size
    return INDEX.repeat(count) + "${CSI}${count}A" + SAVE_CURSOR + "\r${CSI}${count}L" +
        lines.joinToString(CRLF) + RESTORE_CURSOR + "${CSI}${count}B"
}

