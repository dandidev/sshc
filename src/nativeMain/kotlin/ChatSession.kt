package io.github.dandidev.sshc

import kotlin.time.Duration

private const val HELP_TEXT =
    "* /nick <name>   change your name\r\n" +
    "* /color <name>  change your color (/color random picks one)\r\n" +
    "* /quit          leave (or Ctrl-C, Ctrl-D)\r\n" +
    "* //text         send text starting with a slash\r\n"

// One user taking part in the chat: acts on what they type, and shows them what happens.
// Connects the terminal to the hub, and knows nothing about SSH.
class ChatSession(
    val user: ChatUser,
    private val hub: Hub,
    private val terminal: Terminal,
    private val clock: () -> Duration,
) {
    private val messageTokens = TokenBucket(MESSAGE_BURST, MESSAGES_PER_SECOND, clock())

    var quitRequested = false
        private set

    fun join() = hub.join(user)

    fun leave() = hub.leave(user)

    fun resize(columns: Int) {
        terminal.columns = columns
    }

    fun receive(bytes: ByteArray) {
        terminal.accept(bytes)
        while (!quitRequested) { // after a quit, ignore the rest
            when (val input = terminal.next()) {
                null -> return
                TerminalInput.Quit -> quitRequested = true
                is TerminalInput.Line -> handleLine(input.text)
            }
        }
    }

    // Shows everything that happened since the last call.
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
            is Input.Usage -> terminal.print("* usage: ${input.text}\r\n")
            is Input.Unknown -> terminal.print("* unknown command ${input.command}, try /help\r\n")
            is Input.Say -> limited { hub.say(user, input.text) }
            is Input.Nick -> limited { hub.changeNick(user, input.name) }
            is Input.Color -> limited { hub.changeColor(user, input.name) }
        }
        terminal.showPrompt()
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the hub counts.
    private inline fun limited(action: () -> Unit) {
        if (messageTokens.tryTake(clock())) action()
        else terminal.print("* too many messages, this one was not sent\r\n")
    }
}
