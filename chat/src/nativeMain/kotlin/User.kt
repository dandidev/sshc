package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.CLEAR_LINE
import io.github.dandidev.sshc.chat.internal.CRLF
import io.github.dandidev.sshc.chat.internal.CURSOR_POSITION_QUERY
import io.github.dandidev.sshc.chat.internal.ChatEvent
import io.github.dandidev.sshc.chat.internal.InputEvent
import io.github.dandidev.sshc.chat.internal.LineReader
import io.github.dandidev.sshc.chat.internal.MAX_WIDTH
import io.github.dandidev.sshc.chat.internal.MIN_WIDTH
import io.github.dandidev.sshc.chat.internal.ParsedLine
import io.github.dandidev.sshc.chat.internal.Profile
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
private const val INVALID_NAME_NOTICE = "* this name is not allowed, please connect with another one$CRLF"
private const val INPUT_OVERFLOW_NOTICE = "* disconnected: too much input$CRLF"
private const val SHUTDOWN_NOTICE = "$CRLF* server shutting down$CRLF"
private const val EXIT_STATUS_OK = 0
private const val EXIT_STATUS_REFUSED = 1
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
 * One person in the chat, from the moment they enter until they leave: who they are, what they type, what
 * they see, and when and why they go.
 *
 * It exists so that one person is one object, wherever they are: the [room] holds this very user, and so
 * does whoever runs the chat. It reads the lines that come over its [connection] and acts on them, keeps the
 * events the room gives it until they're shown, and turns them into text for a terminal. How many messages
 * may go through is the caller's to say, with [tryTakeMessage]: the user decides which lines count, and when
 * refused ones in a row make them flooding. [onEvents] runs when events start waiting for it.
 */
public class User internal constructor(
    internal val fingerprint: String,
    internal var profile: Profile,
    private val room: Room,
    private val connection: Connection,
    private val tryTakeMessage: () -> Boolean,
    private val onEvents: (User) -> Unit,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
) {
    /** Where the user stands: each phase allows only what makes sense in it. */
    private sealed interface Phase {
        /** The user chats. */
        data object Open : Phase

        /** The user quit: the connection was told, and closes in its own time. */
        data object Quitting : Phase

        /** The user is to be closed, for [reason]. */
        data class Leaving(val reason: LeaveReason) : Phase

        /** The connection is freed, so nothing may touch it. */
        data object Closed : Phase
    }

    private var phase: Phase = Phase.Open
    private val events = ArrayDeque<ChatEvent>()
    private val lines = LineReader()
    private var refusedInARow = 0
    internal var isFlooding = false
        private set
    private var isPromptShown = false
    private var width = DEFAULT_WIDTH
    private var widthAnswer = WidthAnswer.NONE
    private var isRlwrapOn = false

    // Where asking the terminal for its width stands: the question goes out after the prompt, the answer
    // arrives as if typed, and the next Enter reports what happened.
    private enum class WidthAnswer { NONE, TO_ASK, AWAITED, RECEIVED }

    /** Whether the user has gone, or is to be closed: either way, whoever runs the chat is done with them. */
    public val hasLeft: Boolean get() = phase is Phase.Leaving || phase == Phase.Closed

    /** Why the user is leaving, once they are. */
    public val leaveReason: LeaveReason? get() = (phase as? Phase.Leaving)?.reason

    /** Whether [close] has freed the connection, after which nothing else may be called. */
    public val isClosed: Boolean get() = phase == Phase.Closed

    /** Whether the user has asked to go. */
    internal var isQuitRequested: Boolean = false
        private set

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no connection.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Leaving

    /**
     * Acts on what came over the connection. Runs even if the connection has ended since, because what the
     * user sent before that still counts. Only then does the end of their input take effect.
     */
    public fun processInput() {
        if (isClosed) return
        val received = connection.takeReceived()
        if (connection.overflow == LeaveReason.INPUT_OVERFLOW && leaveReason != LeaveReason.INPUT_OVERFLOW) {
            enqueueOutput(INPUT_OVERFLOW_NOTICE) // told once, however much more arrives: close sends it
            leaveFor(LeaveReason.INPUT_OVERFLOW)
        }
        for (bytes in received.bytes) {
            if (hasLeft) break
            receive(bytes)
            if (isFlooding) leaveFor(LeaveReason.FLOODING)
        }
        if (received.hasInputEnded) handleInputEnd()
    }

    /**
     * Has the connection send what it can of the output. Call it outside the handling of input. Once the
     * user quit and their output is out, the connection is told.
     */
    public fun sendOutput() {
        if (!isProducingOutput) return
        connection.send()
        if (connection.overflow == LeaveReason.NOT_READING) leaveFor(LeaveReason.NOT_READING)
        if (isQuitRequested && phase == Phase.Open) {
            if (connection.hasEnded) end() else beginQuit()
        }
    }

    /**
     * Brings the state up to date, once per round. A lost connection gives no other sign, so it has to be
     * checked for. A user who quit or is leaving is gone from the room at once.
     */
    public fun refresh() {
        if ((phase == Phase.Open || phase == Phase.Quitting) && connection.hasEnded) end()
        if (hasLeft || isQuitRequested) room.leave(this)
    }

    /** Sends what fits of the output, then frees the connection, with exit status 1 for a refused name. */
    public fun close() {
        connection.close(if (leaveReason == LeaveReason.INVALID_NAME) EXIT_STATUS_REFUSED else null)
        phase = Phase.Closed
    }

    /** Tells the user the server is shutting down, and closes. */
    public fun shutDown() {
        enqueueOutput(SHUTDOWN_NOTICE)
        sendOutput()
        close()
    }

    /** Enters the room, which settles the final nick and queues the welcome. */
    internal fun join() {
        room.join(this)
    }

    /** Tells the user their name isn't allowed: they never enter the room. */
    internal fun refuseName() {
        enqueueOutput(INVALID_NAME_NOTICE)
        leaveFor(LeaveReason.INVALID_NAME)
    }

    /** Queues [event] until the user is shown it. */
    internal fun post(event: ChatEvent) {
        val wasEmpty = events.isEmpty()
        events.addLast(event)
        if (wasEmpty) onEvents(this)
    }

    /** Returns the queued events, oldest first, and empties the queue. */
    internal fun takeAll(): List<ChatEvent> = events.toList().also { events.clear() }

    /**
     * Acts on what the user sent, stopping at a quit, which sets [isQuitRequested]. Enter moved their
     * cursor to a new line, so that line gets a prompt: one per call, however many lines [bytes] hold.
     * The terminal's answer to `/width` counts only when asked for, and the next Enter confirms it.
     */
    internal fun receive(bytes: ByteArray) {
        for (event in lines.read(bytes)) {
            if (isQuitRequested || isFlooding) break // after either, ignore the rest
            when (event) {
                is InputEvent.Line -> handleLine(event.text)
                is InputEvent.CursorPosition -> acceptWidthAnswer(event.column)
            }
        }
        if (containsLineEnd(bytes) && !isQuitRequested && !isFlooding) {
            reportWidthAnswer()
            enqueueOutput(CLEAR_LINE + promptOf(profile))
            isPromptShown = true
            // After the prompt: the answer shows where the user types, and is part of their next line.
            if (widthAnswer == WidthAnswer.TO_ASK) {
                enqueueOutput(CURSOR_POSITION_QUERY)
                widthAnswer = WidthAnswer.AWAITED
            }
        }
    }

    /** The user won't send anything more: for them, that's the same as a quit. */
    internal fun handleInputEnd() {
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
        if (!isProducingOutput) return
        val waiting = takeAll()
        if (waiting.isEmpty()) return
        when {
            !isPromptShown -> {
                enqueueOutput(waiting.joinToString("", postfix = promptOf(profile)) { render(it) + CRLF })
                isPromptShown = true
            }
            isRlwrapOn -> enqueueOutput(waiting.joinToString("", CLEAR_LINE, promptOf(profile)) { render(it) + CRLF })
            else -> enqueueOutput(insertAboveTypedLine(waiting.flatMap { wrapToWidth(render(it), width) }))
        }
    }

    private fun handleLine(line: String) {
        when (val parsed = parseLine(line)) {
            ParsedLine.Quit -> isQuitRequested = true
            ParsedLine.Help -> enqueueOutput(HELP_TEXT)
            is ParsedLine.Usage -> enqueueOutput("* usage: ${parsed.text}$CRLF")
            is ParsedLine.Unknown -> enqueueOutput("* unknown command ${parsed.command}, try /help$CRLF")
            is ParsedLine.Say -> withinMessageLimit { room.say(this, parsed.text) }
            is ParsedLine.Nick -> withinMessageLimit { room.changeNick(this, parsed.name) }
            is ParsedLine.Color -> withinMessageLimit { room.changeColor(this, parsed.name) }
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

    private fun enqueueOutput(text: String) = connection.enqueue(text.encodeToByteArray())

    // A later reason replaces an earlier one.
    private fun leaveFor(reason: LeaveReason) {
        if (phase != Phase.Closed) phase = Phase.Leaving(reason)
    }

    // The connection is over: a quit is done, or it was lost. Keeps a reason there may already be.
    private fun end() {
        when (phase) {
            Phase.Open -> phase = Phase.Leaving(LeaveReason.CONNECTION_LOST)
            Phase.Quitting -> phase = Phase.Leaving(LeaveReason.QUIT)
            is Phase.Leaving, Phase.Closed -> {}
        }
    }

    private fun beginQuit() {
        connection.quit(EXIT_STATUS_OK)
        phase = Phase.Quitting
    }
}
