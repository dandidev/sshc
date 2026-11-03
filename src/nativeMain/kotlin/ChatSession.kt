package io.github.dandidev.sshc

import kotlin.time.Duration

internal const val MESSAGE_BURST = 8
internal const val MESSAGES_PER_SECOND = 1.0

// Someone who keeps going after this many refused messages isn't just typing fast.
internal const val MAX_REFUSED_IN_A_ROW = 20

private const val TOO_MANY_MESSAGES = "* too many messages, this one was not sent$CRLF"
private const val HELP_TEXT =
    "* /nick <name>   change your name$CRLF" +
    "* /color <name>  change your color (/color random picks one)$CRLF" +
    "* /quit          leave (or Ctrl-C, Ctrl-D)$CRLF" +
    "* //text         send text starting with a slash$CRLF"

/**
 * One user taking part in the chat: acts on what they type, and shows them what happens.
 *
 * It connects the [terminal] to the [hub] and applies the message limit. Knowing nothing about SSH,
 * it lets a whole user's behaviour be tested without sockets.
 */
internal class ChatSession(
    private val user: ChatUser,
    private val hub: Hub,
    private val terminal: Terminal,
    private val clock: () -> Duration,
) {
    private val messageTokens = TokenBucket(MESSAGE_BURST, MESSAGES_PER_SECOND, clock())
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

    /** Tells the terminal it's now [columns] wide. */
    fun resize(columns: Int) {
        terminal.columns = columns
    }

    /** Acts on what the user typed, stopping at a quit, which sets [quitRequested]. */
    fun receive(bytes: ByteArray) {
        terminal.accept(bytes)
        while (!quitRequested && dropReason == null) { // after either, ignore the rest
            when (val input = terminal.next()) {
                null -> return
                TerminalInput.Quit -> quitRequested = true
                is TerminalInput.Line -> handleLine(input.text)
            }
        }
    }

    /** Shows everything that happened since the last call. */
    fun deliver() {
        val events = user.takePending()
        if (events.isNotEmpty()) terminal.showAbove(events.map(::render))
    }

    private fun handleLine(line: String) {
        when (val input = parseLine(line)) {
            Input.Quit -> {
                quitRequested = true
                return
            }
            Input.Help -> terminal.print(HELP_TEXT)
            is Input.Usage -> terminal.print("* usage: ${input.text}$CRLF")
            is Input.Unknown -> terminal.print("* unknown command ${input.command}, try /help$CRLF")
            is Input.Say -> limited { hub.say(user, input.text) }
            is Input.Nick -> limited { hub.changeNick(user, input.name) }
            is Input.Color -> limited { hub.changeColor(user, input.name) }
        }
        if (dropReason == null) terminal.showPrompt()
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the hub counts.
    private inline fun limited(action: () -> Unit) {
        if (messageTokens.tryTake(clock())) {
            refusedInARow = 0
            action()
        } else if (++refusedInARow < MAX_REFUSED_IN_A_ROW) {
            terminal.print(TOO_MANY_MESSAGES)
        } else {
            dropReason = DropReason.FLOODING
            terminal.print("${DropReason.FLOODING.userMessage}$CRLF")
        }
    }
}
