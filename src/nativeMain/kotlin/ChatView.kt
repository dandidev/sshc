package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickPolicy
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.terminal.Span
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor

internal const val TOO_MANY_MESSAGES = "* too many messages, this one was not sent"
internal const val FLOODING_NOTICE = "* disconnected: too many messages"
internal const val INVALID_NAME_NOTICE = "* this name is not allowed, please connect with another one"
internal const val INPUT_OVERFLOW_NOTICE = "* disconnected: too much input"
internal const val SHUTDOWN_NOTICE = "* server shutting down"
internal const val LOGGED_IN_ELSEWHERE_NOTICE = "* logged in from elsewhere"

/** The lines `/help` shows, one command each. */
internal val HELP_LINES = listOf(
    "* /nick <name>   change your name",
    "* /color <name>  change your color (/color random picks one)",
    "* /quit          leave (or Ctrl-C, Ctrl-D)",
    "* /width [n]     wrap messages at n columns; alone, ask your terminal",
    "* /rlwrap on|off on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>",
    "* Ctrl-R         show again what you are typing",
    "* //text         send text starting with a slash",
)

/** What `/help` shows, as it reaches the client, for tests that measure against it. */
internal val HELP_TEXT = HELP_LINES.joinToString("") { "$it\r\n" }

/**
 * What a person sees of the chat: the words and colors of each event, the prompt, and the program's notices.
 *
 * It exists so that what the chat decides and how a screen shows it stay apart: the chat gives events, the
 * terminal lays text out, and this says what the text is.
 */
internal object ChatView {
    /** What stands before the text [user] types: their nick in their color. */
    fun prompt(user: Profile): StyledText = StyledText(colored(user), Span(": "))

    /** The line a person sees for [event]. */
    fun show(event: ChatEvent): StyledText = when (event) {
        is ChatEvent.Welcome -> StyledText(Span("Welcome, "), colored(event.user), Span("! Type /help for commands."))
        is ChatEvent.Joined -> StyledText(Span("* "), colored(event.user), Span(" (${short(event.fingerprint)}) joined"))
        is ChatEvent.Left -> StyledText(Span("* "), colored(event.user), Span(" (${short(event.fingerprint)}) left"))
        is ChatEvent.Said -> StyledText(colored(event.user), Span(": ${event.text}"))
        // the fingerprint shows it's the same person
        is ChatEvent.Renamed -> StyledText(Span("* ${event.oldNick} (${short(event.fingerprint)}) is now "), colored(event.user))
        is ChatEvent.NickTaken -> StyledText(Span("* name '${event.nick}' is taken"))
        is ChatEvent.UnknownColor -> StyledText(Span("* unknown color — try: ${event.known.joinToString(", ")}"))
        is ChatEvent.ColorSet -> StyledText(Span("* color set to ${event.name}"))
    }

    /** What a misused command shows, with [text] telling how to use it. */
    fun usage(text: String): String = "* usage: $text"

    /** What a command no one knows shows. */
    fun unknownCommand(command: String): String = "* unknown command $command, try /help"

    private fun colored(user: Profile): Span = Span(user.nick, textColorOf(user.color))

    private fun short(fingerprint: String): String = NickPolicy.shortFingerprint(fingerprint)

    private fun textColorOf(color: NickColor): TextColor = when (color) {
        NickColor.RED -> TextColor.RED
        NickColor.GREEN -> TextColor.GREEN
        NickColor.YELLOW -> TextColor.YELLOW
        NickColor.BLUE -> TextColor.BLUE
        NickColor.MAGENTA -> TextColor.MAGENTA
        NickColor.CYAN -> TextColor.CYAN
        NickColor.ORANGE -> TextColor.ORANGE
        NickColor.PINK -> TextColor.PINK
    }
}
