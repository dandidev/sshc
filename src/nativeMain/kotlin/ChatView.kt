package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.CurrentRoom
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

private const val HERE_MARK = " (here)"
private const val PRIVATE_SEPARATOR = " | "

// What /help shows besides the commands: keys and forms that aren't commands.
private val HELP_EXTRAS = listOf(
    "Ctrl-R" to "show again what you are typing",
    "//text" to "send text starting with a slash",
)

/** The lines `/help` shows: every listed command from [UserCommand], then [HELP_EXTRAS], in aligned columns. */
internal val HELP_LINES: List<String> = run {
    val commands = UserCommand.entries.mapNotNull { command -> command.help?.let { "${command.word} ${command.arguments}".trim() to it } }
    val entries = commands + HELP_EXTRAS
    val column = entries.maxOf { it.first.length } + 1
    entries.map { (syntax, help) -> "* ${syntax.padEnd(column)}$help" }
}

/** The `/help` text as it reaches the client, for tests that measure against it. */
internal val HELP_TEXT = HELP_LINES.joinToString("") { "$it\r\n" }

/** The words and colors a person sees: each event, each notice and the prompt. The terminal lays them out. */
internal object ChatView {
    /** Returns the prompt: the nick in its color, and in a private room `@` and the other's nick before it. */
    fun show(prompt: Prompt): StyledText = when (val room = prompt.room) {
        CurrentRoom.Main -> StyledText(colored(prompt.user), Span(": "))
        is CurrentRoom.Private -> StyledText(Span(PRIVATE_PREFIX), colored(room.other), Span(PRIVATE_SEPARATOR), colored(prompt.user), Span(": "))
    }

    /** Returns the line a person sees for [event]. */
    fun show(event: ChatEvent): StyledText = when (event) {
        is ChatEvent.Welcome -> StyledText(Span("Welcome, "), colored(event.user), Span("! Type /help for commands."))
        is ChatEvent.Joined -> StyledText(Span("* "), colored(event.user), Span(" (${short(event.fingerprint)}) joined"))
        is ChatEvent.Left -> StyledText(Span("* "), colored(event.user), Span(" (${short(event.fingerprint)}) left"))
        // A private line starts as its sender's prompt does, so both see what the sender typed.
        is ChatEvent.Said -> event.to?.let { StyledText(Span(PRIVATE_PREFIX), colored(it), Span(PRIVATE_SEPARATOR), colored(event.user), Span(": ${event.text}")) }
            ?: StyledText(colored(event.user), Span(": ${event.text}"))
        // the fingerprint shows it's the same person
        is ChatEvent.Renamed -> StyledText(Span("* ${event.oldNick} (${short(event.fingerprint)}) is now "), colored(event.user))
        is ChatEvent.NickTaken -> StyledText(Span("* name '${event.nick}' is taken"))
        is ChatEvent.UnknownColor -> StyledText(Span("* unknown color — try: ${event.known.joinToString(", ")}"))
        is ChatEvent.ColorSet -> StyledText(Span("* color set to ${event.name}"))
        // the room's mark, the same the person types to answer
        is ChatEvent.PrivateNotice -> StyledText(Span("* $PRIVATE_PREFIX"), colored(event.user), Span(" wrote to you"))
        is ChatEvent.WentTo -> StyledText(listOf(Span("* you are in ")) + roomSpans(event.room))
        is ChatEvent.ConversationLeft -> StyledText(Span("* "), colored(event.user), Span(" left the conversation"))
        is ChatEvent.YouLeftConversation -> StyledText(Span("* you left the conversation with "), colored(event.other))
        is ChatEvent.ConversationDeleted -> StyledText(Span("* "), colored(event.user), Span(" deleted the conversation"))
        is ChatEvent.YouDeletedConversation -> StyledText(Span("* you deleted the conversation with "), colored(event.other))
        is ChatEvent.Rooms -> StyledText(roomListSpans(event))
        ChatEvent.TooManyConversations -> StyledText(Span("* too many conversations, leave or delete one first"))
        is ChatEvent.ConversationClosed -> StyledText(Span("* "), colored(event.user), Span(" left the chat, so the conversation is closed"))
        is ChatEvent.NoConversation -> StyledText(Span("* no conversation with ${event.nick}"))
        is ChatEvent.NotHere -> StyledText(Span("* ${event.nick} is not here"))
        ChatEvent.NotToYourself -> StyledText(Span("* you can't write to yourself"))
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

    private fun roomListSpans(rooms: ChatEvent.Rooms): List<Span> {
        val spans = mutableListOf(Span("* rooms: $MAIN_ROOM_NAME${hereMark(rooms.isMainCurrent)}"))
        for (conversation in rooms.conversations) {
            spans += Span(", $PRIVATE_PREFIX")
            spans += colored(conversation.other)
            if (conversation.isCurrent) spans += Span(HERE_MARK)
        }
        return spans
    }

    private fun hereMark(isHere: Boolean) = if (isHere) HERE_MARK else ""

    // The name of a room as people type it: #main, or @ and the other's nick in their color.
    private fun roomSpans(room: CurrentRoom): List<Span> = when (room) {
        CurrentRoom.Main -> listOf(Span(MAIN_ROOM_NAME))
        is CurrentRoom.Private -> listOf(Span(PRIVATE_PREFIX), colored(room.other))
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
