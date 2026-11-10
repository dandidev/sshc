package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.CLEAR_LINE
import io.github.dandidev.sshc.chat.internal.CURSOR_POSITION_QUERY
import io.github.dandidev.sshc.chat.internal.ChatUser
import io.github.dandidev.sshc.chat.internal.InputEvent
import io.github.dandidev.sshc.chat.internal.LineReader
import io.github.dandidev.sshc.chat.internal.MAX_WIDTH
import io.github.dandidev.sshc.chat.internal.MIN_WIDTH
import io.github.dandidev.sshc.chat.internal.ParsedLine
import io.github.dandidev.sshc.chat.internal.Room
import io.github.dandidev.sshc.chat.internal.containsLineEnd
import io.github.dandidev.sshc.chat.internal.insertAboveTypedLine
import io.github.dandidev.sshc.chat.internal.parseLine
import io.github.dandidev.sshc.chat.internal.promptOf
import io.github.dandidev.sshc.chat.internal.render
import io.github.dandidev.sshc.chat.internal.wrapToWidth

// Someone who keeps going after this many refused messages isn't just pasting a long text.
public const val MAX_REFUSED_IN_A_ROW: Int = 100

private const val TOO_MANY_MESSAGES = "* too many messages, this one was not sent$CRLF"
private const val FLOODING_NOTICE = "* disconnected: too many messages$CRLF"
private const val DEFAULT_WIDTH = 80
private const val PRESS_ENTER_FOR_SIZE = "* press Enter to send your terminal size$CRLF"
private const val RLWRAP_ON = "* rlwrap on$CRLF"
private const val RLWRAP_OFF = "* rlwrap off$CRLF"
private const val NO_SIZE_SENT = "* your terminal didn't send its size, try /width <columns>$CRLF"
public const val HELP_TEXT: String =
    "* /nick <name>   change your name$CRLF" +
    "* /color <name>  change your color (/color random picks one)$CRLF" +
    "* /quit          leave (or Ctrl-C, Ctrl-D)$CRLF" +
    "* /width [n]     wrap messages at n columns; alone, ask your terminal$CRLF" +
    "* /rlwrap on|off on if you joined with rlwrap -A ssh -T -p <port> <name>@<host>$CRLF" +
    "* Ctrl-R         show again what you are typing$CRLF" +
    "* //text         send text starting with a slash$CRLF"

/**
 * One user taking part in the chat: acts on the lines they send, and shows them what happens.
 *
 * It connects the client's bytes to the [room] and applies the message limits. Knowing nothing about
 * SSH, it lets a whole user's behaviour be tested without sockets. Output goes out through [enqueueOutput].
 * How many messages may go through is the caller's to say, with [tryTakeMessage]: this decides which
 * lines count, and when refused ones in a row make the user flooding.
 */
public class ChatSession internal constructor(
    private val user: ChatUser,
    private val room: Room,
    private val enqueueOutput: (String) -> Unit,
    private val tryTakeMessage: () -> Boolean,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
) {
    private val lines = LineReader()
    private var refusedInARow = 0
    private var isPromptShown = false
    private var width = DEFAULT_WIDTH
    private var widthAnswer = WidthAnswer.NONE
    private var isRlwrapOn = false

    // Where asking the terminal for its width stands: the question goes out after the prompt, the answer
    // arrives as if typed, and the next Enter reports what happened.
    private enum class WidthAnswer { NONE, TO_ASK, AWAITED, RECEIVED }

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
     * The terminal's answer to `/width` counts only when asked for, and the next Enter confirms it.
     */
    public fun receive(bytes: ByteArray) {
        for (event in lines.read(bytes)) {
            if (isQuitRequested || isFlooding) break // after either, ignore the rest
            when (event) {
                is InputEvent.Line -> handleLine(event.text)
                is InputEvent.CursorPosition -> acceptWidthAnswer(event.column)
            }
        }
        if (containsLineEnd(bytes) && !isQuitRequested && !isFlooding) {
            reportWidthAnswer()
            enqueueOutput(CLEAR_LINE + promptOf(user.profile))
            isPromptShown = true
            // After the prompt: the answer shows where the user types, and is part of their next line.
            if (widthAnswer == WidthAnswer.TO_ASK) {
                enqueueOutput(CURSOR_POSITION_QUERY)
                widthAnswer = WidthAnswer.AWAITED
            }
        }
    }

    /** The user won't send anything more: for them, that's the same as a quit. */
    public fun handleInputEnd() {
        if (!isQuitRequested) enqueueOutput(CRLF) // so that what the client prints next doesn't follow the prompt
        isQuitRequested = true
    }

    /**
     * Shows everything that happened since the last call. Until the first prompt, as with the welcome, the
     * events are followed by one. After that the user may be typing a line the server can't see:
     * - By default the events go above it and the line moves down unchanged. Clearing it would leave text
     *   on the client that it can't see but still erases and sends.
     * - With rlwrap on, a tool such as `rlwrap` holds the line and draws it again after the prompt, however
     *   long it is. So the line is cleared, and the events and a new prompt take its place.
     */
    public fun deliver() {
        val events = user.takeAll()
        if (events.isEmpty()) return
        when {
            !isPromptShown -> {
                enqueueOutput(events.joinToString("", postfix = promptOf(user.profile)) { render(it) + CRLF })
                isPromptShown = true
            }
            isRlwrapOn -> enqueueOutput(events.joinToString("", CLEAR_LINE, promptOf(user.profile)) { render(it) + CRLF })
            else -> enqueueOutput(insertAboveTypedLine(events.flatMap { wrapToWidth(render(it), width) }))
        }
    }

    private fun handleLine(line: String) {
        when (val parsed = parseLine(line)) {
            ParsedLine.Quit -> isQuitRequested = true
            ParsedLine.Help -> enqueueOutput(HELP_TEXT)
            is ParsedLine.Usage -> enqueueOutput("* usage: ${parsed.text}$CRLF")
            is ParsedLine.Unknown -> enqueueOutput("* unknown command ${parsed.command}, try /help$CRLF")
            is ParsedLine.Say -> withinMessageLimit { room.say(user, parsed.text) }
            is ParsedLine.Nick -> withinMessageLimit { room.changeNick(user, parsed.name) }
            is ParsedLine.Color -> withinMessageLimit { room.changeColor(user, parsed.name) }
            is ParsedLine.Width -> setWidth(parsed.columns)
            is ParsedLine.Rlwrap -> {
                isRlwrapOn = parsed.isOn
                enqueueOutput(if (parsed.isOn) RLWRAP_ON else RLWRAP_OFF)
            }
            ParsedLine.AskWidth -> {
                widthAnswer = WidthAnswer.TO_ASK
                enqueueOutput(PRESS_ENTER_FOR_SIZE)
            }
        }
    }

    private fun setWidth(columns: Int) {
        width = columns
        widthAnswer = WidthAnswer.NONE
        enqueueOutput(widthSetText())
    }

    // Only the first answer after asking counts: any other one may be a key, or a client's trick.
    private fun acceptWidthAnswer(column: Int) {
        if (widthAnswer != WidthAnswer.AWAITED) return
        width = column.coerceIn(MIN_WIDTH, MAX_WIDTH)
        widthAnswer = WidthAnswer.RECEIVED
    }

    private fun reportWidthAnswer() {
        when (widthAnswer) {
            WidthAnswer.RECEIVED -> enqueueOutput(widthSetText())
            WidthAnswer.AWAITED -> enqueueOutput(NO_SIZE_SENT)
            WidthAnswer.NONE, WidthAnswer.TO_ASK -> return
        }
        widthAnswer = WidthAnswer.NONE
    }

    private fun widthSetText() = "* width set to $width$CRLF"

    // Replies that concern only the sender stay outside the limit; whatever reaches the room counts.
    private inline fun withinMessageLimit(action: () -> Unit) {
        if (tryTakeMessage()) {
            refusedInARow = 0
            action()
        } else if (++refusedInARow < maxRefusedInARow) {
            enqueueOutput(TOO_MANY_MESSAGES)
        } else {
            isFlooding = true
            enqueueOutput(FLOODING_NOTICE)
        }
    }
}
