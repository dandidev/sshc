package io.github.dandidev.sshc

import kotlin.time.Duration

internal const val MESSAGE_BURST = 8
internal const val MESSAGES_PER_SECOND = 1.0

// Someone who keeps going after this many refused messages isn't just pasting a long text.
internal const val MAX_REFUSED_IN_A_ROW = 100

private const val TOO_MANY_MESSAGES = "* too many messages, this one was not sent$CRLF"
private const val HELP_TEXT =
    "* /nick <name>   change your name$CRLF" +
    "* /color <name>  change your color (/color random picks one)$CRLF" +
    "* /quit          leave (or Ctrl-C, Ctrl-D)$CRLF" +
    "* //text         send text starting with a slash$CRLF"

/**
 * One user taking part in the chat: acts on the lines they send, and shows them what happens.
 *
 * It connects the client's bytes to the [hub] and applies the message limits. Knowing nothing about
 * SSH, it lets a whole user's behaviour be tested without sockets. Output goes out through [write].
 */
internal class ChatSession(
    private val user: ChatUser,
    private val hub: Hub,
    private val write: (String) -> Unit,
    private val clock: () -> Duration,
    messageBurst: Int = MESSAGE_BURST,
    messagesPerSecond: Double = MESSAGES_PER_SECOND,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
) {
    private val lines = LineReader()
    private val messageTokens = TokenBucket(messageBurst, messagesPerSecond, clock())
    private var refusedInARow = 0

    /** Whether the user has asked to leave. */
    var quitRequested = false
        private set

    /** Which rule the user broke, if they're to be thrown out. */
    var dropReason: DropReason? = null
        private set

    /** Enters the room. */
    fun join() = hub.join(user)

    /** Leaves the room. Calling it again does nothing. */
    fun leave() = hub.leave(user)

    /** Acts on what the user sent, stopping at a quit, which sets [quitRequested]. */
    fun receive(bytes: ByteArray) {
        for (line in lines.accept(bytes)) {
            if (quitRequested || dropReason != null) return // after either, ignore the rest
            handleLine(line)
        }
    }

    /** The user won't send anything more: for them, that's the same as a quit. */
    fun endOfInput() {
        quitRequested = true
    }

    /** Shows everything that happened since the last call. */
    fun deliver() {
        val events = user.takePending()
        if (events.isNotEmpty()) write(events.joinToString("") { render(it) + CRLF })
    }

    private fun handleLine(line: String) {
        when (val input = parseLine(line)) {
            Input.Quit -> quitRequested = true
            Input.Help -> write(HELP_TEXT)
            is Input.Usage -> write("* usage: ${input.text}$CRLF")
            is Input.Unknown -> write("* unknown command ${input.command}, try /help$CRLF")
            is Input.Say -> limited { hub.say(user, input.text) }
            is Input.Nick -> limited { hub.changeNick(user, input.name) }
            is Input.Color -> limited { hub.changeColor(user, input.name) }
        }
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the hub counts.
    private inline fun limited(action: () -> Unit) {
        if (messageTokens.tryTake(clock())) {
            refusedInARow = 0
            action()
        } else if (++refusedInARow < maxRefusedInARow) {
            write(TOO_MANY_MESSAGES)
        } else {
            dropReason = DropReason.FLOODING
            write("${DropReason.FLOODING.userMessage}$CRLF")
        }
    }
}
