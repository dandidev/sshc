package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.ClientOverflow
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Placement
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_OK = 0

/**
 * One person's visit over one connection, joining the [client], its [terminal] and the [user], and deciding when
 * and why it ends. What changes the chat goes to [commandLog]; [joinId] names this visit's join, so that its leave
 * can't let a later visit's user go. Messages pass the [floodGuard] under the user's key, so a new login doesn't
 * start with a fresh allowance. Reactor thread only.
 */
internal class Visit(
    private val client: SshClient,
    val user: User,
    val joinId: String,
    private val commandLog: CommandLog,
    private val floodGuard: FloodGuard,
    pickColor: () -> NickColor,
) {
    /** Where the visit stands, each phase allowing only what makes sense in it. */
    private sealed interface Phase {
        data object Open : Phase

        /** The person quit: the client was told, and closes the connection itself. */
        data object Quitting : Phase

        /** The visit is to be closed, with a [dropReason] if the server throws the person out. */
        data class Ending(val dropReason: DropReason?) : Phase

        /** The client is freed, so nothing may touch it. */
        data object Closed : Phase
    }

    private val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
    private val commandContext = CommandContext(
        user, terminal,
        propose = commandLog::propose,
        pickColor = pickColor,
        write = ::write,
        requestQuit = { isQuitRequested = true },
    )
    private var phase: Phase = Phase.Open
    private var isQuitRequested = false
    private var isFlooding = false
    private var hasLeft = false

    val clientIp: String get() = client.clientIp

    /** libssh's explanation of why the connection ended, or null if it has none. */
    val endError: String? get() = client.endError

    /** Whether the visit is to be closed or already is; either way, the loop is done with it. */
    val shouldClose: Boolean get() = phase is Phase.Ending || phase == Phase.Closed

    val dropReason: DropReason? get() = (phase as? Phase.Ending)?.dropReason

    /**
     * Whether the connection was lost, as opposed to ended by a quit or a drop, so that the person may come back
     * before they leave the chat.
     */
    val isLost: Boolean get() = phase is Phase.Ending && dropReason == null && !isQuitRequested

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

    /**
     * Brings the state up to date after the visit was signalled or something was sent to it. The person leaves the
     * chat once the visit is over, unless the connection was lost: then it is for whoever holds the visit to
     * decide when.
     */
    fun refresh() {
        if ((phase == Phase.Open || phase == Phase.Quitting) && client.hasEnded) end()
        if ((shouldClose || isQuitRequested) && !isLost && !hasLeft) leave()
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
            handle(parseLine(line))
        }
        if (input.hasLineEnd && !isQuitRequested && !isFlooding) terminal.prompt(promptText())
    }

    private fun handle(line: TypedLine) {
        when (line) {
            is TypedLine.Message -> withinMessageLimit { commandLog.propose(ChatCommand.Say(user.fingerprint, line.text)) }
            is TypedLine.Command -> run(line.command, line.argument)
            is TypedLine.Misused -> write(line.command.usage())
            is TypedLine.Unknown -> write(Notice.UnknownCommand(line.word))
        }
    }

    private fun run(command: UserCommand, argument: String) {
        if (command.countsAsMessage) withinMessageLimit { command.run(argument, commandContext) } else command.run(argument, commandContext)
    }

    // Replies that concern only the sender stay outside the limit; whatever reaches the chat counts.
    private inline fun withinMessageLimit(action: () -> Unit) {
        when (floodGuard.check(user.fingerprint)) {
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

    // Once: the log would otherwise get the same leave every round.
    private fun leave() {
        hasLeft = true
        commandLog.propose(ChatCommand.LeaveChat(user.fingerprint, joinId))
    }

    private fun write(notice: Notice) = terminal.write(ChatView.show(notice), notice.placement)

    private fun promptText() = ChatView.show(Prompt(user.profile, user.currentRoom))

    private fun beginQuit() {
        client.quit(EXIT_STATUS_OK)
        phase = Phase.Quitting
    }
}
