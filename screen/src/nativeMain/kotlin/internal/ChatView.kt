package io.github.dandidev.sshc.screen.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.JoinRefusal
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRefusal
import io.github.dandidev.sshc.chat.Nick
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.terminal.TextSpan
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor

// What every line of the server's own starts with.
private const val MARK = "${Screen.NOTICE_MARK} "

internal const val TOO_MANY_MESSAGES_NOTICE = "${MARK}too many messages, this one was not sent"
internal const val FLOODING_NOTICE = "${MARK}disconnected: too many messages"
internal const val INPUT_OVERFLOW_NOTICE = "${MARK}disconnected: too much input"
internal const val SHUTDOWN_NOTICE = "${MARK}server shutting down"
// The rule is told, so that a person whose name is refused knows what to change; its limits are the ones enforced.
private const val NOT_ALLOWED = "this name is not allowed (only visible characters, at most ${Nick.MAX_LENGTH}, no space " +
    "at either end and no ${Screen.NOTICE_MARK} at the start)"

internal const val ALREADY_LOGGED_IN_NOTICE = "${MARK}you are already logged in, please try again in a minute"

/** The words and colors a person sees: each event, each notice, the prompt and what the screen says of itself. */
internal object ChatView {
    /** Returns what stands before the text a person types: the nick of their [profile] in its color. */
    fun prompt(profile: Profile): StyledText = StyledText(colored(profile), TextSpan(": "))

    /** Returns the line a person sees for [event]. */
    fun show(event: ChatEvent): StyledText = when (event) {
        is ChatEvent.Welcome -> StyledText(TextSpan("Welcome, "), colored(event.profile), TextSpan("! Type /help for commands."))
        is ChatEvent.Joined -> StyledText(TextSpan(MARK), colored(event.profile), TextSpan(" (${event.fingerprint.short}) joined"))
        is ChatEvent.Left -> StyledText(TextSpan(MARK), colored(event.profile), TextSpan(" (${event.fingerprint.short}) left"))
        is ChatEvent.Said -> StyledText(colored(event.profile), TextSpan(": ${event.text}"))
        // the fingerprint shows it's the same person
        is ChatEvent.NickChanged -> StyledText(TextSpan("$MARK${event.oldNick} (${event.fingerprint.short}) is now "), colored(event.profile))
        is ChatEvent.ColorChanged -> plain("${MARK}color set to ${event.profile.color.label}")
        is ChatEvent.JoinRefused -> plain(
            when (val refusal = event.refusal) {
                JoinRefusal.AlreadyIn -> ALREADY_LOGGED_IN_NOTICE
                is JoinRefusal.NickTaken -> "${MARK}name '${refusal.nick}' is taken, please connect with another one"
            },
        )
        is ChatEvent.NickRefused -> plain(
            when (event.refusal) {
                NickRefusal.Taken -> "${MARK}name '${event.wantedNick}' is taken"
                NickRefusal.Unchanged -> "${MARK}you are already ${event.oldNick}"
            },
        )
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
        Notice.NickNotAllowed -> listOf(plain("$MARK$NOT_ALLOWED, please connect with another one"))
        // the name isn't shown back: what makes it no nick may be what can't be seen
        Notice.NickChangeNotAllowed -> listOf(plain("$MARK$NOT_ALLOWED"))
        Notice.ShuttingDown -> listOf(plain(SHUTDOWN_NOTICE))
    }

    val pressEnterForSize: List<StyledText> get() = listOf(plain("${MARK}press Enter to send your terminal size"))

    val rlwrapOn: List<StyledText> get() = listOf(plain("${MARK}rlwrap on"))

    val rlwrapOff: List<StyledText> get() = listOf(plain("${MARK}rlwrap off"))

    /** Returns the lines that tell the width of the terminal: [columns], or null if it was asked and sent none. */
    fun widthReport(columns: Int?): List<StyledText> = listOf(
        plain(if (columns == null) "${MARK}your terminal didn't send its size, try /width <columns>" else "${MARK}width set to $columns"),
    )

    // In two aligned columns.
    private fun helpLines(entries: List<HelpEntry>): List<StyledText> {
        val column = entries.maxOf { it.syntax.length } + 1
        return entries.map { plain("$MARK${it.syntax.padEnd(column)}${it.help}") }
    }

    private fun plain(text: String): StyledText = StyledText(TextSpan(text))

    private fun colored(profile: Profile): TextSpan = TextSpan(profile.nick, textColorOf(profile.color))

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
