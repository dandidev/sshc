package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.CRLF
import io.github.dandidev.sshc.chat.shortFingerprint

// Turns chat vocabulary into text for an ANSI terminal. The only place that knows these codes and texts.

/** Moves to the start of the current line and erases it, which removes the prompt shown there. */
internal const val CLEAR_LINE = "\r\u001b[K"

private const val RESET = "\u001b[0m"

private const val INDEX = "\u001bD" // one line down, scrolling at the bottom; keeps the column
private const val SAVE_CURSOR = "\u001b7"
private const val RESTORE_CURSOR = "\u001b8"
private const val CSI = "\u001b["
private const val ESC = '\u001b'
private const val SPACE = ' '

/**
 * Asks the terminal for its width: the cursor goes as far right as it can, reports where it is, and goes
 * back. The answer arrives as if the user typed it.
 */
internal const val CURSOR_POSITION_QUERY = "\u001b7\u001b[999C\u001b[6n\u001b8"

/**
 * Breaks [text] into lines of at most [columns] characters, between words where it can and inside a word
 * that is longer than a line. Terminal codes, such as colors, take no columns; every other character
 * takes one, which is wrong only for the few that are two columns wide.
 */
internal fun wrapToWidth(text: String, columns: Int): List<String> {
    val lines = mutableListOf<String>()
    val line = StringBuilder()
    var width = 0
    var lastSpace = -1 // where in line the last space is, if any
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
 * Writes [lines] above the line the user is typing, which moves down with the cursor where it was. The
 * server can't see that line, the client's terminal holds it: moving it keeps the screen in step with what
 * the terminal will erase and send. Each line must fit the width of the screen, which the server doesn't
 * know: a longer one wraps over the typed line.
 */
internal fun insertAboveTypedLine(lines: List<String>): String {
    val count = lines.size
    return INDEX.repeat(count) + "${CSI}${count}A" + SAVE_CURSOR + "\r${CSI}${count}L" +
        lines.joinToString(CRLF) + RESTORE_CURSOR + "${CSI}${count}B"
}

private fun NickColor.toAnsi(): String = when (this) {
    NickColor.RED -> "\u001b[31m"
    NickColor.GREEN -> "\u001b[32m"
    NickColor.YELLOW -> "\u001b[33m"
    NickColor.BLUE -> "\u001b[34m"
    NickColor.MAGENTA -> "\u001b[35m"
    NickColor.CYAN -> "\u001b[36m"
    NickColor.ORANGE -> "\u001b[38;5;208m" // 256-color palette
    NickColor.PINK -> "\u001b[38;5;213m"
}

/** The name of [user] in their color. */
internal fun colored(user: Profile): String = "${user.color.toAnsi()}${user.nick}$RESET"

/** What stands before the text [user] types. */
internal fun promptOf(user: Profile): String = "${colored(user)}: "

/** The line a terminal shows for [event]. */
internal fun render(event: ChatEvent): String = when (event) {
    is ChatEvent.Welcome -> "Welcome, ${colored(event.user)}! Type /help for commands."
    is ChatEvent.Joined -> "* ${colored(event.user)} (${shortFingerprint(event.fingerprint)}) joined"
    is ChatEvent.Left -> "* ${colored(event.user)} (${shortFingerprint(event.fingerprint)}) left"
    is ChatEvent.Said -> "${colored(event.user)}: ${event.text}"
    // the fingerprint shows it's the same person
    is ChatEvent.Renamed -> "* ${event.oldNick} (${shortFingerprint(event.fingerprint)}) is now ${colored(event.user)}"
    is ChatEvent.NickTaken -> "* name '${event.nick}' is taken"
    is ChatEvent.UnknownColor -> "* unknown color — try: ${event.known.joinToString(", ")}"
    is ChatEvent.ColorSet -> "* color set to ${event.name}"
}
