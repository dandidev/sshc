package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.screen.internal.ChatView
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.Terminal

// The API of the module `screen`: the only file that declares anything public. What the client sends goes into a
// [Screen], and what the person is to be told goes in as data: [ChatEvent]s and [Notice]s.

/**
 * Everything one person sees and types over one connection, and the one way into the module: it knows how their
 * terminal works, and the words and colors for what they are told. [output] only queues; [profile] gives how the
 * person looks, for the prompt, and someone who is only told something needs none. Reactor thread only.
 */
public class Screen(
    output: (String) -> Unit,
    profile: () -> Profile? = { null },
) {
    private val terminal = Terminal(
        output = output,
        prompt = { profile()?.let(ChatView::prompt) ?: StyledText() },
        widthReport = ChatView::widthReport,
    )

    /**
     * Passes each line that [bytes] finish to [onLine], then writes the prompt if an Enter was among them. Once
     * [onLine] returns false, the other lines are dropped and no prompt follows.
     */
    public fun read(bytes: ByteArray, onLine: (String) -> Boolean): Unit = terminal.read(bytes, onLine)

    /** Shows [events] of what happened in the chat while the person may be typing. */
    public fun show(events: List<ChatEvent>): Unit = terminal.showMeanwhile(events.map(ChatView::show))

    /** Tells the person [notice] as the reply to what they have just entered. */
    public fun tell(notice: Notice): Unit = terminal.show(ChatView.show(notice))

    /** Ends the cursor's line and tells the person [notice], if any, as the last thing of the connection. */
    public fun end(notice: Notice? = null): Unit = terminal.showLast(notice?.let(ChatView::show).orEmpty())

    /** Asks the terminal for its width and tells the person to press Enter, whose answer is told them then. */
    public fun askWidth() {
        terminal.askWidth()
        terminal.show(ChatView.pressEnterForSize)
    }

    /** Sets the width to [columns] and confirms it; returns false, telling nothing, if it's out of range. */
    public fun trySetWidth(columns: Int): Boolean {
        if (!terminal.trySetWidth(columns)) return false
        terminal.show(ChatView.widthReport(columns))
        return true
    }

    /** Switches to the way of writing for `rlwrap`, which holds the typed line, and confirms it. */
    public fun turnRlwrapOn() {
        terminal.turnRlwrapOn()
        terminal.show(ChatView.rlwrapOn)
    }

    /** Switches back to writing above the typed line, and confirms it. */
    public fun turnRlwrapOff() {
        terminal.turnRlwrapOff()
        terminal.show(ChatView.rlwrapOff)
    }

    public companion object {
        /** The character every line of the server's own starts with, which a nick therefore mustn't. */
        public const val NOTICE_MARK: Char = '*'
    }
}

/** One thing a person can type, its [syntax], with the [help] that says what it does. */
public data class HelpEntry(val syntax: String, val help: String)

/** A message to one person, as data; the [Screen] has its words. */
public sealed interface Notice {
    /** The list of what can be typed, one of the [entries] a line. */
    public data class Help(val entries: List<HelpEntry>) : Notice

    /** A command used wrongly, with [text] telling how to use it. */
    public data class Usage(val text: String) : Notice

    /** A line that starts like a [command] no one knows. */
    public data class UnknownCommand(val command: String) : Notice

    /** A `/color` with a word that is no color; [known] are the colors there are. */
    public data class UnknownColor(val known: List<String>) : Notice

    /** A message refused by the message limit. */
    public data object TooManyMessages : Notice

    /** The person is dropped for flooding. */
    public data object Flooding : Notice

    /** The person is dropped for sending too much input. */
    public data object InputOverflow : Notice

    /** The person's name is no nick as it is, by the chat's [rules]; written before anything else. */
    public data class NickNotAllowed(val rules: NickRules) : Notice

    /** The nick that the person's name makes is taken. */
    public data class NickTaken(val nick: String) : Notice

    /** A wish for the [nick], which someone else has. */
    public data class NickChangeTaken(val nick: String) : Notice

    /** A wish for a nick that isn't a nick as it is, by the chat's [rules]. */
    public data class NickChangeNotAllowed(val rules: NickRules) : Notice

    /** A wish for [nick], the nick the person has. */
    public data class NickUnchanged(val nick: String) : Notice

    /** The person's color is [color] now. */
    public data class ColorChanged(val color: NickColor) : Notice

    /** The person's key is in the chat already, so the person is. */
    public data object AlreadyLoggedIn : Notice

    /** The server is stopping. */
    public data object ShuttingDown : Notice
}
