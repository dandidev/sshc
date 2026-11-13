package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.Command
import io.github.dandidev.sshc.chat.CommandParser
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.ClientOverflow
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Placement
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_OK = 0

/**
 * One person's visit over one connection, joining the [client], its [terminal] and the [user], and deciding when
 * and why it ends. Messages pass the [floodGuard] under [floodKey]. Reactor thread only.
 */
internal class ClientSession(
    private val client: SshClient,
    val user: User,
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    private val floodKey: String,
) {
    /** Where the visit stands, each phase allowing only what makes sense in it. */
    private sealed interface Phase {
        data object Open : Phase

        /** The person quit: the client was told, and closes the connection itself. */
        data object Quitting : Phase

        /** The session is to be closed, with a [dropReason] if the server throws the person out. */
        data class Ending(val dropReason: DropReason?) : Phase

        /** The client is freed, so nothing may touch it. */
        data object Closed : Phase
    }

    private val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
    private var phase: Phase = Phase.Open
    private var isQuitRequested = false
    private var isFlooding = false

    val clientIp: String get() = client.clientIp

    /** Whether the session is to be closed or already is; either way, the loop is done with it. */
    val shouldClose: Boolean get() = phase is Phase.Ending || phase == Phase.Closed

    val dropReason: DropReason? get() = (phase as? Phase.Ending)?.dropReason

    /** Whether [close] has freed the client; nothing else may be called after it. */
    val isClosed: Boolean get() = phase == Phase.Closed

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no client.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Ending

    /**
     * Acts on what the client sent, even after a hang-up, as what came before still counts; the input's end takes
     * effect last.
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
        if (isProducingOutput) terminal.write(user.takeEvents().map(ChatView::show), Placement.Event(promptText()))
    }

    /** Sends the output, the only way it leaves; call it outside input handling, as sending runs libssh's poll. */
    fun sendOutput() {
        if (!isProducingOutput) return
        client.send()
        if (client.overflow == ClientOverflow.OUTPUT) markDropped(DropReason.NOT_READING)
        if (isQuitRequested && phase == Phase.Open) {
            if (client.hasEnded) end() else beginQuit()
        }
    }

    /** Brings the state up to date once per round, as a lost client gives no other sign. */
    fun refresh() {
        if ((phase == Phase.Open || phase == Phase.Quitting) && client.hasEnded) end()
        if (shouldClose || isQuitRequested) chat.leave(user)
    }

    /** Sends what it can of the output, then frees the client. */
    fun close() {
        client.close()
        phase = Phase.Closed
    }

    /** Tells the person the server is shutting down, and closes. */
    fun shutDown() = closeWithNotice(Notice.ShuttingDown)

    /**
     * Tells the person they logged in from elsewhere, and closes. The user stays in the chat, so nobody sees them
     * leave.
     */
    fun closeForNewLogin() = closeWithNotice(Notice.LoggedInElsewhere)

    private fun closeWithNotice(notice: Notice) {
        write(notice)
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
        if (input.hasLineEnd && !isQuitRequested && !isFlooding) terminal.prompt(promptText())
    }

    private fun handle(command: Command) {
        when (command) {
            Command.Quit -> isQuitRequested = true
            Command.Help -> write(Notice.Help)
            is Command.Usage -> write(Notice.Usage(command.text))
            is Command.Unknown -> write(Notice.UnknownCommand(command.command))
            is Command.Say -> withinMessageLimit { chat.say(user, command.text) }
            is Command.Nick -> withinMessageLimit { chat.changeNick(user, command.name) }
            is Command.Color -> withinMessageLimit { chat.changeColor(user, command.name) }
        }
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the chat counts.
    private inline fun withinMessageLimit(action: () -> Unit) {
        when (floodGuard.check(floodKey)) {
            FloodGuard.Verdict.Allowed -> action()
            FloodGuard.Verdict.Refused -> write(Notice.TooManyMessages)
            FloodGuard.Verdict.Flooding -> {
                isFlooding = true
                write(Notice.Flooding)
            }
        }
    }

    // The person won't send anything more: for them, that's the same as a quit.
    private fun handleInputEnd() {
        // So that what the client prints next doesn't follow the prompt.
        if (!isQuitRequested) terminal.write(emptyList(), Placement.Last)
        isQuitRequested = true
    }

    // Told once, however much more arrives: close sends it.
    private fun dropForInputOverflow() {
        write(Notice.InputOverflow)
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

    private fun write(notice: Notice) = terminal.write(ChatView.show(notice), notice.placement)

    private fun promptText() = ChatView.show(Prompt(user.profile))

    private fun beginQuit() {
        client.quit(EXIT_STATUS_OK)
        phase = Phase.Quitting
    }
}
