package io.github.dandidev.sshc

// Turns chat vocabulary into text for an ANSI terminal. The only place that knows these codes and texts.

internal const val CRLF = "\r\n"

/** Moves to the start of the current line and erases it, which removes the prompt shown there. */
internal const val CLEAR_LINE = "\r\u001b[K"

private const val RESET = "\u001b[0m"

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
