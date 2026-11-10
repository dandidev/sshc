package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.ChatUser
import io.github.dandidev.sshc.chat.internal.ParsedLine
import io.github.dandidev.sshc.chat.internal.Room
import io.github.dandidev.sshc.chat.internal.parseLine
import io.github.dandidev.sshc.chat.internal.promptOf
import io.github.dandidev.sshc.chat.internal.render
import io.github.dandidev.sshc.terminal.Terminal

// Someone who keeps going after this many refused messages isn't just pasting a long text.
public const val MAX_REFUSED_IN_A_ROW: Int = 100

private const val TOO_MANY_MESSAGES = "* too many messages, this one was not sent"
private const val FLOODING_NOTICE = "* disconnected: too many messages"
private val HELP_LINES = listOf(
    "* /nick <name>   change your name",
    "* /color <name>  change your color (/color random picks one)",
    "* /quit          leave (or Ctrl-C, Ctrl-D)",
    "* /width [n]     wrap messages at n columns; alone, ask your terminal",
    "* /rlwrap on|off on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>",
    "* Ctrl-R         show again what you are typing",
    "* //text         send text starting with a slash",
)
public val HELP_TEXT: String = HELP_LINES.joinToString("") { it + CRLF }

/**
 * One user taking part in the chat: acts on the lines they send, and shows them what happens.
 *
 * It connects the client's bytes to the [room] and applies the message limits. Knowing nothing about
 * SSH, it lets a whole user's behaviour be tested without sockets. Its [terminal] reads the lines and
 * lays out the text, which goes out through [enqueueOutput]. How many messages may go through is the
 * caller's to say, with [tryTakeMessage]: this decides which lines count, and when refused ones in a row
 * make the user flooding.
 */
public class ChatSession internal constructor(
    private val user: ChatUser,
    private val room: Room,
    enqueueOutput: (String) -> Unit,
    private val tryTakeMessage: () -> Boolean,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
) {
    private val terminal = Terminal(enqueueOutput)
    private var refusedInARow = 0

    /** Whether the user has asked to leave. */
    public var isQuitRequested: Boolean = false
        private set

    /** Whether the user kept sending refused messages, and is to be thrown out. */
    public var isFlooding: Boolean = false
        private set

    /** Enters the room. */
    public fun join() {
        room.join(user)
    }

    /** Leaves the room. Calling it again does nothing. */
    public fun leave() {
        room.leave(user)
    }

    /**
     * Acts on what the user sent, stopping at a quit, which sets [isQuitRequested]. Enter moved their
     * cursor to a new line, so that line gets a prompt: one per call, however many lines [bytes] hold.
     */
    public fun receive(bytes: ByteArray) {
        val input = terminal.read(bytes)
        for (line in input.lines) {
            if (isQuitRequested || isFlooding) break // after either, ignore the rest
            if (!terminal.tryHandleCommand(line)) handleLine(line)
        }
        if (input.hasLineEnd && !isQuitRequested && !isFlooding) terminal.prompt(promptOf(user.profile))
    }

    /** The user won't send anything more: for them, that's the same as a quit. */
    public fun handleInputEnd() {
        if (!isQuitRequested) terminal.newLine() // so that what the client prints next doesn't follow the prompt
        isQuitRequested = true
    }

    /** Shows everything that happened since the last call, the way its [terminal] lays it out. */
    public fun deliver() {
        terminal.show(user.takeAll().map(::render), promptOf(user.profile))
    }

    private fun handleLine(line: String) {
        when (val parsed = parseLine(line)) {
            ParsedLine.Quit -> isQuitRequested = true
            ParsedLine.Help -> HELP_LINES.forEach(terminal::writeLine)
            is ParsedLine.Usage -> terminal.writeLine("* usage: ${parsed.text}")
            is ParsedLine.Unknown -> terminal.writeLine("* unknown command ${parsed.command}, try /help")
            is ParsedLine.Say -> withinMessageLimit { room.say(user, parsed.text) }
            is ParsedLine.Nick -> withinMessageLimit { room.changeNick(user, parsed.name) }
            is ParsedLine.Color -> withinMessageLimit { room.changeColor(user, parsed.name) }
        }
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the room counts.
    private inline fun withinMessageLimit(action: () -> Unit) {
        if (tryTakeMessage()) {
            refusedInARow = 0
            action()
        } else if (++refusedInARow < maxRefusedInARow) {
            terminal.writeLine(TOO_MANY_MESSAGES)
        } else {
            isFlooding = true
            terminal.writeLine(FLOODING_NOTICE)
        }
    }
}
