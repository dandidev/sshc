package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.terminal.Placement
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_OK = 0

/**
 * One person's visit over one connection, joining the [client], its [terminal] and the [user], and deciding when
 * and why it ends, which [leaveReason] tells; what follows from it is for whoever holds the visit. What changes the chat goes to [commandLog]. Messages pass the [floodGuard] under the user's key,
 * so a new login doesn't start with a fresh allowance. The answer to the person's own `/nick` goes to the log.
 * Reactor thread only.
 */
internal class Visit(
    private val client: ClientConnection,
    val user: User,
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

    private val terminal = Terminal(output = { client.queue(it.encodeToByteArray()) })
    private val commandContext = CommandContext(
        user, terminal,
        propose = commandLog::propose,
        pickColor = pickColor,
        show = ::show,
        requestQuit = { isQuitRequested = true },
    )
    private var phase: Phase = Phase.Open
    private var isQuitRequested = false
    private var isFlooding = false

    val clientAddress: String get() = client.clientAddress

    /** Whether the visit is to be closed or already is; either way, the loop is done with it. */
    val shouldClose: Boolean get() = phase is Phase.Ending || phase == Phase.Closed

    private val dropReason: DropReason? get() = (phase as? Phase.Ending)?.dropReason

    /**
     * Why the visit ends, once that is decided, or null while it goes on. A quit is decided when the person asks to
     * go, a drop when the server throws them out, and a lost connection when it is found ended.
     */
    val leaveReason: LeaveReason?
        get() {
            val dropped = dropReason
            return when {
                dropped != null -> LeaveReason.Dropped(dropped)
                isQuitRequested -> LeaveReason.Quit
                phase is Phase.Ending -> LeaveReason.Lost(client.disconnectReason)
                else -> null
            }
        }

    /** Whether [close] has freed the client; nothing else may be called after it. */
    val isClosed: Boolean get() = phase == Phase.Closed

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no client.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Ending

    /**
     * Acts on what the client sent, even after a hang-up, as what came before still counts; the input's end takes
     * effect last.
     */
    fun processReceived() {
        if (isClosed) return
        val received = client.takeReceived()
        if (client.overflowedBuffer == Buffer.INPUT && dropReason != DropReason.INPUT_OVERFLOW) dropForInputOverflow()
        for (bytes in received.chunks) {
            if (shouldClose) break
            receive(bytes)
            if (isFlooding) markDropped(DropReason.FLOODING)
        }
        if (received.isEndOfInput) handleInputEnd()
    }

    /** Shows the person what happened to them, unless they have quit, and logs the answer to their own nick change. */
    fun showEvents() {
        val events = user.takeEvents()
        events.forEach(::logIfOwnNickChange)
        if (isProducingOutput) terminal.show(events.map(ChatView::show), Placement.Meanwhile(promptText()))
    }

    // The chat answers a nick change only with events: the room hears of a change, only the person of a refused one.
    private fun logIfOwnNickChange(event: ChatEvent) {
        when (event) {
            is ChatEvent.NickChanged ->
                if (event.fingerprint == user.fingerprint) logNick(event.oldNick, "changed to ${quoted(event.profile.nick)}")
            is ChatEvent.NickTaken -> logNick(user.profile.nick, "not changed to ${quoted(event.nick)}: nick taken")
            is ChatEvent.NickNotAllowed -> logNick(user.profile.nick, "not changed to ${quoted(event.nick)}: nick not allowed")
            is ChatEvent.Welcome, is ChatEvent.Joined, is ChatEvent.Left, is ChatEvent.Said, is ChatEvent.ColorChanged -> {}
        }
    }

    private fun logNick(nick: String, what: String) {
        Log.info("Nickname ${quoted(nick)} ${user.fingerprint} $what")
    }

    /** Sends the output, the only way it leaves; call it outside input handling, as sending runs libssh's poll. */
    fun flush() {
        if (!isProducingOutput) return
        client.flush()
        if (client.overflowedBuffer == Buffer.OUTPUT) markDropped(DropReason.NOT_READING)
        if (isQuitRequested && phase == Phase.Open) {
            if (client.isDisconnected) end() else beginQuit()
        }
    }

    /** Brings the state up to date after the visit was signalled or something was sent to it. */
    fun endIfDisconnected() {
        if ((phase == Phase.Open || phase == Phase.Quitting) && client.isDisconnected) end()
    }

    /** Sends what it can of the output, then frees the client. */
    fun close() {
        client.closeNow()
        phase = Phase.Closed
    }

    /**
     * Tells the person the server is shutting down, closes, and returns why the visit ended: the reason already
     * decided, such as a quit still waiting for the client, otherwise the shutdown.
     */
    fun shutDown(): LeaveReason {
        val reason = leaveReason ?: LeaveReason.Shutdown // read first, as sending the notice can change it
        show(Notice.ShuttingDown)
        flush()
        close()
        return reason
    }

    // Enter moved the cursor to a new line, so that line gets a prompt: one per call, however many lines
    // the bytes hold. A quit or flooding stops the rest.
    private fun receive(bytes: ByteArray) {
        val typed = terminal.read(bytes)
        for (line in typed.lines) {
            if (isQuitRequested || isFlooding) break
            withinMessageLimit { handle(parseLine(line)) }
        }
        if (typed.hasLineEnd && !isQuitRequested && !isFlooding) terminal.showPrompt(promptText())
    }

    private fun handle(line: ParsedLine) {
        when (line) {
            is ParsedLine.Message -> commandLog.propose(ChatCommand.Say(user.fingerprint, line.text))
            is ParsedLine.Command -> line.command.run(line.argument, commandContext)
            is ParsedLine.Misused -> show(line.command.usage())
            is ParsedLine.Unknown -> show(Notice.UnknownCommand(line.word))
        }
    }

    // Every typed line counts, so that a reply, which can be much longer than the line, is no way to flood.
    private inline fun withinMessageLimit(action: () -> Unit) {
        when (floodGuard.check(user.fingerprint)) {
            FloodGuard.Verdict.Allowed -> action()
            FloodGuard.Verdict.Refused -> show(Notice.TooManyMessages)
            FloodGuard.Verdict.Flooding -> {
                isFlooding = true
                show(Notice.Flooding)
            }
        }
    }

    // The person won't send anything more: for them, that's the same as a quit.
    private fun handleInputEnd() {
        // So that what the client prints next doesn't follow the prompt.
        if (!isQuitRequested) terminal.show(emptyList(), Placement.Last)
        isQuitRequested = true
    }

    // Told once, however much more arrives: close sends it.
    private fun dropForInputOverflow() {
        show(Notice.InputOverflow)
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

    private fun show(notice: Notice) = terminal.show(ChatView.show(notice), notice.placement)

    private fun promptText() = ChatView.show(Prompt(user.profile))

    private fun beginQuit() {
        client.closeGracefully(EXIT_STATUS_OK)
        phase = Phase.Quitting
    }
}
