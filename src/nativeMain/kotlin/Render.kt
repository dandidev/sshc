package io.github.dandidev.sshc

// Turns chat vocabulary into text for an ANSI terminal. The only place that knows these codes and texts.

internal const val CRLF = "\r\n"

/** Moves to the start of the current line and erases it, which removes the prompt shown there. */
internal const val CLEAR_LINE = "\r\u001b[K"

private const val RESET = "\u001b[0m"

private const val INDEX = "\u001bD" // one line down, scrolling at the bottom; keeps the column
private const val SAVE_CURSOR = "\u001b7"
private const val RESTORE_CURSOR = "\u001b8"
private const val CSI = "\u001b["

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

private fun ChatColor.toAnsi(): String = when (this) {
    ChatColor.RED -> "\u001b[31m"
    ChatColor.GREEN -> "\u001b[32m"
    ChatColor.YELLOW -> "\u001b[33m"
    ChatColor.BLUE -> "\u001b[34m"
    ChatColor.MAGENTA -> "\u001b[35m"
    ChatColor.CYAN -> "\u001b[36m"
    ChatColor.ORANGE -> "\u001b[38;5;208m" // 256-color palette
    ChatColor.PINK -> "\u001b[38;5;213m"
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
