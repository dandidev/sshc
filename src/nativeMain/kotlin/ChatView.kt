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

/** The `/help` text as it reaches the client, for tests that measure against it. */
internal val HELP_TEXT = HELP_LINES.joinToString("") { "$it\r\n" }

/** The words and colors a person sees: each event, each notice and the prompt. The terminal lays them out. */
internal object ChatView {
    /** Returns the prompt: the nick in its color. */
    fun show(prompt: Prompt): StyledText = StyledText(colored(prompt.user), Span(": "))

    /** Returns the line a person sees for [event]. */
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

    /** Returns the lines a person sees for [notice]: one, or the whole list for `/help`. */
    fun show(notice: Notice): List<StyledText> = when (notice) {
        Notice.Help -> HELP_LINES.map(::plain)
        is Notice.Usage -> listOf(plain("* usage: ${notice.text}"))
        is Notice.UnknownCommand -> listOf(plain("* unknown command ${notice.command}, try /help"))
        Notice.TooManyMessages -> listOf(plain(TOO_MANY_MESSAGES))
        Notice.Flooding -> listOf(plain(FLOODING_NOTICE))
        Notice.InputOverflow -> listOf(plain(INPUT_OVERFLOW_NOTICE))
        Notice.NameRefused -> listOf(plain(INVALID_NAME_NOTICE))
        Notice.ShuttingDown -> listOf(plain(SHUTDOWN_NOTICE))
        Notice.LoggedInElsewhere -> listOf(plain(LOGGED_IN_ELSEWHERE_NOTICE))
    }

    private fun plain(text: String): StyledText = StyledText(Span(text))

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
