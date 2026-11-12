package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.Command
import io.github.dandidev.sshc.chat.CommandParser
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.ClientOverflow
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_OK = 0

/**
 * One person's visit over one connection: their [client], their [terminal], and the [user] they are in
 * the chat.
 *
 * It exists to join the three for as long as the connection lasts: what the client sends goes through the
 * terminal into lines, a line becomes a command for the [chat], a message passes the [floodGuard] first,
 * which counts it under [floodKey],
 * and what happened to the user goes back out through the terminal. It also decides when the visit ends
 * and why: a quit, a lost connection, or a rule the person broke. Reactor thread only.
 */
internal class ClientSession(
    private val client: SshClient,
    val user: User,
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    private val floodKey: String,
) {
    /** Where the visit stands: each phase allows only what makes sense in it. */
    private sealed interface Phase {
        /** The person chats. */
        data object Open : Phase

        /** The person quit: the client was told, and closes the connection itself. */
        data object Quitting : Phase

        /** The session is to be closed, for [dropReason] if the server throws the person out. */
        data class Ending(val dropReason: DropReason?) : Phase

        /** The client is freed, so nothing may touch it. */
        data object Closed : Phase
    }

    private val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
    private var phase: Phase = Phase.Open
    private var isQuitRequested = false
    private var isFlooding = false

    /** The client's numeric address. */
    val clientIp: String get() = client.clientIp

    /** Whether the session is to be closed, or already is: either way, the loop is done with it. */
    val shouldClose: Boolean get() = phase is Phase.Ending || phase == Phase.Closed

    /** Why the server is throwing the person out, if it is. */
    val dropReason: DropReason? get() = (phase as? Phase.Ending)?.dropReason

    /** Whether [close] has freed the client, after which nothing else may be called. */
    val isClosed: Boolean get() = phase == Phase.Closed

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no client.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Ending

    /**
     * Acts on what the client has sent. Runs even if the client has hung up since, because what it
     * sent before that still counts. Only then does the end of its input take effect.
     */
    fun processInput() {
        if (isClosed) return
        val received = client.takeInput()
        if (client.overflow == ClientOverflow.INPUT && dropReason != DropReason.INPUT_OVERFLOW) dropForInputOverflow()
        for (bytes in received.bytes) {
            if (shouldClose) break
            receive(bytes)
            if (isFlooding) markDropped(DropReason.FLOODING)
        }
        if (received.hasEnded) handleInputEnd()
    }

    /** Shows the person what happened to them, unless they have quit. */
    fun deliverEvents() {
        if (isProducingOutput) terminal.show(user.takeEvents().map(ChatView::show), ChatView.prompt(user.profile))
    }

    /**
     * Has the client send what it can of the output. The only way output leaves, and it must run outside
     * the handling of input: sending runs libssh's poll, which can bring more input. Once the person quit
     * and their output is out, the client is told.
     */
    fun sendOutput() {
        if (!isProducingOutput) return
        client.send()
        if (client.overflow == ClientOverflow.OUTPUT) markDropped(DropReason.NOT_READING)
        if (isQuitRequested && phase == Phase.Open) {
            if (client.hasEnded) end() else beginQuit()
        }
    }

    /**
     * Brings the state up to date, once per round. A lost client gives no other sign, so it has to be
     * checked for. A person who quit is gone from the chat, even while the connection closes.
     */
    fun refresh() {
        if ((phase == Phase.Open || phase == Phase.Quitting) && client.hasEnded) end()
        if (shouldClose || isQuitRequested) chat.leave(user)
    }

    /** Has the client send what it can of the output, then frees it. */
    fun close() {
        client.close()
        phase = Phase.Closed
    }

    /** Tells the person the server is shutting down, and closes. */
    fun shutDown() = closeWithNotice(SHUTDOWN_NOTICE)

    /**
     * Tells the person they logged in from elsewhere, and closes. Their user stays in the chat: it goes on
     * with the new login's session, so nobody sees them leave.
     */
    fun closeForNewLogin() = closeWithNotice(LOGGED_IN_ELSEWHERE_NOTICE)

    private fun closeWithNotice(notice: String) {
        terminal.newLine()
        terminal.writeLine(notice)
        sendOutput()
        close()
    }

    // Enter moved the cursor to a new line, so that line gets a prompt: one per call, however many lines
    // the bytes hold. A quit or flooding stops the rest.
    private fun receive(bytes: ByteArray) {
        val input = terminal.read(bytes)
        for (line in input.lines) {
            if (isQuitRequested || isFlooding) break
            if (!terminal.tryHandleCommand(line)) handle(CommandParser.parse(line))
        }
        if (input.hasLineEnd && !isQuitRequested && !isFlooding) terminal.prompt(ChatView.prompt(user.profile))
    }

    private fun handle(command: Command) {
        when (command) {
            Command.Quit -> isQuitRequested = true
            Command.Help -> terminal.writeLines(HELP_LINES)
            is Command.Usage -> terminal.writeLine(ChatView.usage(command.text))
            is Command.Unknown -> terminal.writeLine(ChatView.unknownCommand(command.command))
            is Command.Say -> withinMessageLimit { chat.say(user, command.text) }
            is Command.Nick -> withinMessageLimit { chat.changeNick(user, command.name) }
            is Command.Color -> withinMessageLimit { chat.changeColor(user, command.name) }
        }
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the chat counts.
    private inline fun withinMessageLimit(action: () -> Unit) {
        when (floodGuard.check(floodKey)) {
            FloodGuard.Verdict.Allowed -> action()
            FloodGuard.Verdict.Refused -> terminal.writeLine(TOO_MANY_MESSAGES)
            FloodGuard.Verdict.Flooding -> {
                isFlooding = true
                terminal.writeLine(FLOODING_NOTICE)
            }
        }
    }

    // The person won't send anything more: for them, that's the same as a quit.
    private fun handleInputEnd() {
        if (!isQuitRequested) terminal.newLine() // so that what the client prints next doesn't follow the prompt
        isQuitRequested = true
    }

    // Told once, however much more arrives: close sends it.
    private fun dropForInputOverflow() {
        terminal.writeLine(INPUT_OVERFLOW_NOTICE)
        markDropped(DropReason.INPUT_OVERFLOW)
    }

    // A later drop reason replaces an earlier one.
    private fun markDropped(reason: DropReason) {
        if (phase != Phase.Closed) phase = Phase.Ending(reason)
    }

    // Ending without a reason keeps the one there may already be.
    private fun end() {
        if (phase == Phase.Open || phase == Phase.Quitting) phase = Phase.Ending(dropReason = null)
    }

    private fun beginQuit() {
        client.quit(EXIT_STATUS_OK)
        phase = Phase.Quitting
    }
}
