package io.github.dandidev.sshc.view

import io.github.dandidev.sshc.chat.NickColor

/** One thing a person can type, its [syntax], with the [help] that says what it does. */
internal data class HelpEntry(val syntax: String, val help: String)

/** A message of the program to one person, as data; [ChatView] gives its words. */
internal sealed interface Notice {
    /** The list of what can be typed, one of the [entries] a line. */
    data class Help(val entries: List<HelpEntry>) : Notice

    /** A command used wrongly, with [text] telling how to use it. */
    data class Usage(val text: String) : Notice

    /** A line that starts like a [command] no one knows. */
    data class UnknownCommand(val command: String) : Notice

    /** A `/color` with a word that is no color; [known] are the colors there are. */
    data class UnknownColor(val known: List<String>) : Notice

    /** A message refused by the message limit. */
    data object TooManyMessages : Notice

    /** The person is dropped for flooding. */
    data object Flooding : Notice

    /** The person is dropped for sending too much input. */
    data object InputOverflow : Notice

    /** The person's name is no nick as it is, by the chat's rule; written before anything else. */
    data object NickNotAllowed : Notice

    /** The nick that the person's name makes is taken. */
    data class NickTaken(val nick: String) : Notice

    /** A wish for the [nick], which someone else has. */
    data class NickChangeTaken(val nick: String) : Notice

    /** A wish for a nick that isn't a nick as it is. */
    data object NickChangeNotAllowed : Notice

    /** A wish for [nick], the nick the person has. */
    data class NickUnchanged(val nick: String) : Notice

    /** The person's color is [color] now. */
    data class ColorChanged(val color: NickColor) : Notice

    /** The person's key is in the chat already, so the person is. */
    data object AlreadyLoggedIn : Notice

    /** The server is stopping. */
    data object ShuttingDown : Notice

    /** The terminal is asked for its width after the next prompt, and answers with an Enter. */
    data object PressEnterForSize : Notice

    /** The width of the person's terminal is [columns] now. */
    data class WidthSet(val columns: Int) : Notice

    /** The terminal was asked for its width and sent none. */
    data object NoSizeSent : Notice

    /** The screen is written as `rlwrap` needs it now. */
    data object RlwrapOn : Notice

    /** The screen is written above the typed line again. */
    data object RlwrapOff : Notice
}
