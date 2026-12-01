package io.github.dandidev.sshc.screen.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.terminal.Span
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor

// What every line of the server's own starts with.
private const val MARK = "${Screen.NOTICE_MARK} "

internal const val TOO_MANY_MESSAGES_NOTICE = "${MARK}too many messages, this one was not sent"
internal const val FLOODING_NOTICE = "${MARK}disconnected: too many messages"
internal const val INPUT_OVERFLOW_NOTICE = "${MARK}disconnected: too much input"
internal const val SHUTDOWN_NOTICE = "${MARK}server shutting down"
internal const val ALREADY_LOGGED_IN_NOTICE = "${MARK}you are already logged in, please try again in a minute"

// A fingerprint is shown without its prefix and cut short, which is enough to tell two people apart next to a name.
private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8

/** The words and colors a person sees: each event, each notice, the prompt and what the screen says of itself. */
internal object ChatView {
    /** Returns what stands before the text a person types: the nick of their [profile] in its color. */
    fun prompt(profile: Profile): StyledText = StyledText(colored(profile), Span(": "))

    /** Returns the line a person sees for [event]. */
    fun show(event: ChatEvent): StyledText = when (event) {
        is ChatEvent.Welcome -> StyledText(Span("Welcome, "), colored(event.profile), Span("! Type /help for commands."))
        is ChatEvent.Joined -> StyledText(Span(MARK), colored(event.profile), Span(" (${short(event.fingerprint)}) joined"))
        is ChatEvent.Left -> StyledText(Span(MARK), colored(event.profile), Span(" (${short(event.fingerprint)}) left"))
        is ChatEvent.Said -> StyledText(colored(event.profile), Span(": ${event.text}"))
        // the fingerprint shows it's the same person
        is ChatEvent.NickChanged -> StyledText(Span("$MARK${event.oldNick} (${short(event.fingerprint)}) is now "), colored(event.profile))
    }

    /** Returns the lines a person sees for [notice]: one, or the whole list for `/help`. */
    fun show(notice: Notice): List<StyledText> = when (notice) {
        is Notice.Help -> helpLines(notice.entries)
        is Notice.Usage -> listOf(plain("${MARK}usage: ${notice.text}"))
        is Notice.UnknownCommand -> listOf(plain("${MARK}unknown command ${notice.command}, try /help"))
        is Notice.UnknownColor -> listOf(plain("${MARK}unknown color — try: ${notice.known.joinToString(", ")}"))
        Notice.TooManyMessages -> listOf(plain(TOO_MANY_MESSAGES_NOTICE))
        Notice.Flooding -> listOf(plain(FLOODING_NOTICE))
        Notice.InputOverflow -> listOf(plain(INPUT_OVERFLOW_NOTICE))
        is Notice.NickNotAllowed ->
            listOf(plain("$MARK${notAllowed(notice.rules)}, please connect with another one"))
        is Notice.NickTaken -> listOf(plain("${MARK}name '${notice.nick}' is taken, please connect with another one"))
        is Notice.NickChangeTaken -> listOf(plain("${MARK}name '${notice.nick}' is taken"))
        // the name isn't shown back: what makes it no nick may be what can't be seen
        is Notice.NickChangeNotAllowed -> listOf(plain("$MARK${notAllowed(notice.rules)}"))
        is Notice.NickUnchanged -> listOf(plain("${MARK}you are already ${notice.nick}"))
        is Notice.ColorChanged -> listOf(plain("${MARK}color set to ${notice.color.label}"))
        Notice.AlreadyLoggedIn -> listOf(plain(ALREADY_LOGGED_IN_NOTICE))
        Notice.ShuttingDown -> listOf(plain(SHUTDOWN_NOTICE))
    }

    val pressEnterForSize: List<StyledText> get() = listOf(plain("${MARK}press Enter to send your terminal size"))

    val rlwrapOn: List<StyledText> get() = listOf(plain("${MARK}rlwrap on"))

    val rlwrapOff: List<StyledText> get() = listOf(plain("${MARK}rlwrap off"))

    /** Returns the lines that tell the width of the terminal: [columns], or null if it was asked and sent none. */
    fun widthReport(columns: Int?): List<StyledText> = listOf(
        plain(if (columns == null) "${MARK}your terminal didn't send its size, try /width <columns>" else "${MARK}width set to $columns"),
    )

    // The rule is told, so that a person whose name is refused knows what to change.
    private fun notAllowed(rules: NickRules): String =
        "this name is not allowed (only visible characters, at most ${rules.maxLength}, no space at either end and " +
            "no ${rules.reservedFirst} at the start)"

    // In two aligned columns.
    private fun helpLines(entries: List<HelpEntry>): List<StyledText> {
        val column = entries.maxOf { it.syntax.length } + 1
        return entries.map { plain("$MARK${it.syntax.padEnd(column)}${it.help}") }
    }

    private fun plain(text: String): StyledText = StyledText(Span(text))

    private fun colored(profile: Profile): Span = Span(profile.nick, textColorOf(profile.color))

    private fun short(fingerprint: Fingerprint): String =
        fingerprint.text.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)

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
