package io.github.dandidev.sshc.view

import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.terminal.Placement

/**
 * A message of the program to one person, as data; [ChatView] gives its words. Each knows its [placement]:
 * a reply goes right after the person's Enter, a closing one ends the connection's output.
 */
internal sealed interface Notice {
    val placement: Placement

    /** The list of commands, as the [lines] that the commands give. */
    data class Help(val lines: List<String>) : Notice {
        override val placement = Placement.Reply
    }

    /** A command used wrongly, with [text] telling how to use it. */
    data class Usage(val text: String) : Notice {
        override val placement = Placement.Reply
    }

    /** A line that starts like a [command] no one knows. */
    data class UnknownCommand(val command: String) : Notice {
        override val placement = Placement.Reply
    }

    /** A `/color` with a word that is no color; [known] are the colors there are. */
    data class UnknownColor(val known: List<String>) : Notice {
        override val placement = Placement.Reply
    }

    /** A message refused by the message limit. */
    data object TooManyMessages : Notice {
        override val placement = Placement.Reply
    }

    /** The person is dropped for flooding. */
    data object Flooding : Notice {
        override val placement = Placement.Reply
    }

    /** The person is dropped for sending too much input. */
    data object InputOverflow : Notice {
        override val placement = Placement.Reply
    }

    /** The person's name is no nick as it is, by the chat's rule; written before anything else. */
    data object NickNotAllowed : Notice {
        override val placement = Placement.Reply
    }

    /** The nick that the person's name makes is taken. */
    data class NickTaken(val nick: String) : Notice {
        override val placement = Placement.Reply
    }

    /** A wish for the [nick], which someone else has. */
    data class NickChangeTaken(val nick: String) : Notice {
        override val placement = Placement.Reply
    }

    /** A wish for a nick that isn't a nick as it is. */
    data object NickChangeNotAllowed : Notice {
        override val placement = Placement.Reply
    }

    /** A wish for [nick], the nick the person has. */
    data class NickUnchanged(val nick: String) : Notice {
        override val placement = Placement.Reply
    }

    /** The person's color is [color] now. */
    data class ColorChanged(val color: NickColor) : Notice {
        override val placement = Placement.Reply
    }

    /** The person's key is in the chat already, so the person is. */
    data object AlreadyLoggedIn : Notice {
        override val placement = Placement.Reply
    }

    /** The server is stopping. */
    data object ShuttingDown : Notice {
        override val placement = Placement.Last
    }

}
