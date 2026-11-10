package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.shortFingerprint
import io.github.dandidev.sshc.terminal.Span
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor

// What a person sees of the chat's events, in words and colors. How the colors look is the terminal's.

private fun NickColor.toTextColor(): TextColor = when (this) {
    NickColor.RED -> TextColor.RED
    NickColor.GREEN -> TextColor.GREEN
    NickColor.YELLOW -> TextColor.YELLOW
    NickColor.BLUE -> TextColor.BLUE
    NickColor.MAGENTA -> TextColor.MAGENTA
    NickColor.CYAN -> TextColor.CYAN
    NickColor.ORANGE -> TextColor.ORANGE
    NickColor.PINK -> TextColor.PINK
}

/** The name of [user] in their color. */
internal fun colored(user: Profile): Span = Span(user.nick, user.color.toTextColor())

/** What stands before the text [user] types. */
internal fun promptOf(user: Profile): StyledText = StyledText(colored(user), Span(": "))

/** The line a terminal shows for [event]. */
internal fun render(event: ChatEvent): StyledText = when (event) {
    is ChatEvent.Welcome -> StyledText(Span("Welcome, "), colored(event.user), Span("! Type /help for commands."))
    is ChatEvent.Joined -> StyledText(Span("* "), colored(event.user), Span(" (${shortFingerprint(event.fingerprint)}) joined"))
    is ChatEvent.Left -> StyledText(Span("* "), colored(event.user), Span(" (${shortFingerprint(event.fingerprint)}) left"))
    is ChatEvent.Said -> StyledText(colored(event.user), Span(": ${event.text}"))
    // the fingerprint shows it's the same person
    is ChatEvent.Renamed ->
        StyledText(Span("* ${event.oldNick} (${shortFingerprint(event.fingerprint)}) is now "), colored(event.user))
    is ChatEvent.NickTaken -> StyledText(Span("* name '${event.nick}' is taken"))
    is ChatEvent.UnknownColor -> StyledText(Span("* unknown color — try: ${event.known.joinToString(", ")}"))
    is ChatEvent.ColorSet -> StyledText(Span("* color set to ${event.name}"))
}
