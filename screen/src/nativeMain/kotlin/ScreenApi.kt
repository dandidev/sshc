package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.screen.internal.ClubView
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.Terminal

// The API of the module `screen`: the only file that declares anything public. What the client sends goes into a
// [Screen], and what the person is to be told goes in as data: [ClubEvent]s and [LocalNotice]s.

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
        prompt = { profile()?.let(ClubView::prompt) ?: StyledText() },
        widthReport = { columns -> ClubView.show(columns?.let(LocalNotice::WidthSet) ?: LocalNotice.WidthNotSent) },
    )

    /**
     * Passes each line that [bytes] finish to [onLine], then writes the prompt if an Enter was among them. Once
     * [onLine] returns false, the other lines are dropped and no prompt follows.
     */
    public fun read(bytes: ByteArray, onLine: (String) -> Boolean): Unit = terminal.read(bytes, onLine)

    /** Shows [events] of what happened in the club while the person may be typing. */
    public fun show(events: List<ClubEvent>): Unit = terminal.showMeanwhile(events.mapNotNull(ClubView::show))

    /** Shows [notice] of what became of an earlier line, while the person may be typing. */
    public fun showMeanwhile(notice: LocalNotice): Unit = terminal.showMeanwhile(ClubView.show(notice))

    /** Tells the person [events], the answers to what they have just entered, as the reply, where the cursor is. */
    public fun reply(events: List<ClubEvent>): Unit = terminal.show(events.mapNotNull(ClubView::show))

    /** Tells the person [notice] as the reply to what they have just entered. */
    public fun tell(notice: LocalNotice): Unit = terminal.show(ClubView.show(notice))

    /** Ends the cursor's line and tells the person [notice], if any, as the last thing of the connection. */
    public fun end(notice: LocalNotice? = null): Unit = terminal.showLast(notice?.let(ClubView::show).orEmpty())

    /** Asks the terminal for its width and tells the person to press Enter, whose answer is told them then. */
    public fun askWidth() {
        terminal.askWidth()
        tell(LocalNotice.PressEnterForWidth)
    }

    /** Sets the width to [columns] and confirms it; returns false, telling nothing, if it's out of range. */
    public fun trySetWidth(columns: Int): Boolean {
        if (!terminal.trySetWidth(columns)) return false
        tell(LocalNotice.WidthSet(columns))
        return true
    }

    /** Switches to the way of writing for `rlwrap`, which holds the typed line, and confirms it. */
    public fun turnRlwrapOn() {
        terminal.turnRlwrapOn()
        tell(LocalNotice.RlwrapOn)
    }

    /** Switches back to writing above the typed line, and confirms it. */
    public fun turnRlwrapOff() {
        terminal.turnRlwrapOff()
        tell(LocalNotice.RlwrapOff)
    }

    public companion object {
        /** The character every line of the server's own starts with, which a nick therefore mustn't. */
        public const val NOTICE_MARK: Char = '*'
    }
}

/** One thing a person can type, its [syntax], with the [help] that says what it does. */
public data class HelpEntry(val syntax: String, val help: String)

/**
 * A message to one person from the program on their node, not from the club, as data; the [Screen] has its words.
 * What the club says is a [ClubEvent]: the two are all a person is told.
 */
public sealed interface LocalNotice {
    /** The list of what can be typed, one of the [entries] a line. */
    public data class Help(val entries: List<HelpEntry>) : LocalNotice

    /** A command used wrongly, with [text] telling how to use it. */
    public data class Usage(val text: String) : LocalNotice

    /** A line that starts like a [command] no one knows. */
    public data class UnknownCommand(val command: String) : LocalNotice

    /** A `/color` with a word that is no color; [known] are the colors there are. */
    public data class UnknownColor(val known: List<String>) : LocalNotice

    /** A message refused by the message limit. */
    public data object TooManyMessages : LocalNotice

    /** The person is dropped for flooding. */
    public data object Flooding : LocalNotice

    /** The person is dropped for sending too much input. */
    public data object InputOverflow : LocalNotice

    /** The person's name is no nick as it is, by the rule of [io.github.dandidev.sshc.club.Nick]; written before they are closed. */
    public data object NickNotAllowed : LocalNotice

    /** A wish for a name that is no nick as it is, by the rule of [io.github.dandidev.sshc.club.Nick]. */
    public data object NickChangeNotAllowed : LocalNotice

    /** The person is to press Enter, so that the answer to the question for the width arrives. */
    public data object PressEnterForWidth : LocalNotice

    /** The width is [columns] now. */
    public data class WidthSet(val columns: Int) : LocalNotice

    /** The terminal was asked for its width and sent none. */
    public data object WidthNotSent : LocalNotice

    /** Writing is for `rlwrap` now. */
    public data object RlwrapOn : LocalNotice

    /** Writing is above the typed line again. */
    public data object RlwrapOff : LocalNotice

    /** The club hasn't answered the person's join yet. */
    public data object WaitingToJoin : LocalNotice

    /** The join is given up, as the club didn't answer it; written before the person is closed. */
    public data object JoinTimedOut : LocalNotice

    /** The [line] the person entered has no answer from the club yet. */
    public data class Waiting(val line: String) : LocalNotice

    /** The [line] the person was told was waiting is answered. */
    public data class Sent(val line: String) : LocalNotice

    /** The [line] is given up without an answer, so it may or may not have gone through. */
    public data class NotConfirmed(val line: String) : LocalNotice

    /** The node gives up on the club; written before the person is closed. */
    public data object ClubLost : LocalNotice

    /** The server is stopping. */
    public data object ShuttingDown : LocalNotice
}
