package io.github.dandidev.sshc.screen.internal

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.NickRefusal
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.LocalNotice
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
internal object ClubView {
    /** Returns what stands before the text a person types: the nick of their [profile] in its color. */
    fun prompt(profile: Profile): StyledText = StyledText(colored(profile), TextSpan(": "))

    /** Returns the line a person sees for [event], or null if they see none. */
    fun show(event: ClubEvent): StyledText? = when (event) {
        ClubEvent.MessageSaid -> null
        ClubEvent.Removed -> null // the end of the visit tells it
        is ClubEvent.Welcome -> StyledText(TextSpan("Welcome, "), colored(event.profile), TextSpan("! Type /help for commands."))
        is ClubEvent.Joined -> StyledText(TextSpan(MARK), colored(event.profile), TextSpan(" (${event.fingerprint.short}) joined"))
        is ClubEvent.Left -> StyledText(TextSpan(MARK), colored(event.profile), TextSpan(" (${event.fingerprint.short}) left"))
        is ClubEvent.Said -> StyledText(colored(event.profile), TextSpan(": ${event.text}"))
        is ClubEvent.NickChanged -> renamed(event.oldNick, event.fingerprint, event.profile)
        // The person sees their own rename as the others do.
        is ClubEvent.Renamed -> renamed(event.oldNick, event.fingerprint, event.profile)
        is ClubEvent.ColorChanged -> plain("${MARK}color set to ${event.profile.color.label}")
        is ClubEvent.JoinRefused -> plain(
            when (val refusal = event.refusal) {
                JoinRefusal.AlreadyIn -> ALREADY_LOGGED_IN_NOTICE
                is JoinRefusal.NickTaken -> "${MARK}name '${refusal.nick}' is taken, please connect with another one"
            },
        )
        is ClubEvent.NickRefused -> plain(
            when (event.refusal) {
                NickRefusal.Taken -> "${MARK}name '${event.wantedNick}' is taken"
                NickRefusal.Unchanged -> "${MARK}you are already ${event.oldNick}"
            },
        )
    }

    /** Returns the lines a person sees for [notice]: one, or the whole list for `/help`. */
    fun show(notice: LocalNotice): List<StyledText> = when (notice) {
        is LocalNotice.Help -> helpLines(notice.entries)
        is LocalNotice.Usage -> listOf(plain("${MARK}usage: ${notice.text}"))
        is LocalNotice.UnknownCommand -> listOf(plain("${MARK}unknown command ${notice.command}, try /help"))
        is LocalNotice.UnknownColor -> listOf(plain("${MARK}unknown color — try: ${notice.known.joinToString(", ")}"))
        LocalNotice.TooManyMessages -> listOf(plain(TOO_MANY_MESSAGES_NOTICE))
        LocalNotice.Flooding -> listOf(plain(FLOODING_NOTICE))
        LocalNotice.InputOverflow -> listOf(plain(INPUT_OVERFLOW_NOTICE))
        LocalNotice.NickNotAllowed -> listOf(plain("$MARK$NOT_ALLOWED, please connect with another one"))
        // the name isn't shown back: what makes it no nick may be what can't be seen
        LocalNotice.NickChangeNotAllowed -> listOf(plain("$MARK$NOT_ALLOWED"))
        LocalNotice.WaitingToJoin -> listOf(plain("${MARK}waiting to join"))
        LocalNotice.JoinTimedOut -> listOf(plain("${MARK}could not join, try again later"))
        is LocalNotice.Waiting -> listOf(plain("${MARK}waiting: ${notice.line}"))
        is LocalNotice.Sent -> listOf(plain("${MARK}sent: ${notice.line}"))
        is LocalNotice.NotConfirmed -> listOf(plain("${MARK}not confirmed: ${notice.line}"))
        LocalNotice.ClubLost -> listOf(plain("${MARK}lost contact with the club, please connect again"))
        LocalNotice.ShuttingDown -> listOf(plain(SHUTDOWN_NOTICE))
        LocalNotice.PressEnterForWidth -> listOf(plain("${MARK}press Enter to send your terminal size"))
        is LocalNotice.WidthSet -> listOf(plain("${MARK}width set to ${notice.columns}"))
        LocalNotice.WidthNotSent -> listOf(plain("${MARK}your terminal didn't send its size, try /width <columns>"))
        LocalNotice.RlwrapOn -> listOf(plain("${MARK}rlwrap on"))
        LocalNotice.RlwrapOff -> listOf(plain("${MARK}rlwrap off"))
    }

    // In two aligned columns.
    private fun helpLines(entries: List<HelpEntry>): List<StyledText> {
        val column = entries.maxOf { it.syntax.length } + 1
        return entries.map { plain("$MARK${it.syntax.padEnd(column)}${it.help}") }
    }

    // The fingerprint shows it's the same person.
    private fun renamed(oldNick: Nick, fingerprint: Fingerprint, profile: Profile): StyledText =
        StyledText(TextSpan("$MARK$oldNick (${fingerprint.short}) is now "), colored(profile))

    private fun plain(text: String): StyledText = StyledText(TextSpan(text))

    private fun colored(profile: Profile): TextSpan = TextSpan(profile.nick.toString(), textColorOf(profile.color))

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
