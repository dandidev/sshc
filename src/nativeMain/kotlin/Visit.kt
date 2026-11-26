package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApi
import io.github.dandidev.sshc.terminal.Placement
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_OK = 0

/**
 * One person's visit over one connection, joining the [client], its [terminal] and the person's key, [fingerprint], and deciding when
 * and why it ends, which [leaveReason] tells; what follows from it is for whoever holds the visit. What changes the
 * chat goes to [commandLog]. Messages pass the [floodGuard] under the user's key, so a new login doesn't start with a
 * fresh allowance. Reactor thread only.
 */
internal class Visit(
    val client: ClientId,
    /** The client's address and port, for the log. */
    val clientAddress: String,
    val fingerprint: String,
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

    private val terminal = Terminal(output = { SshApi.send(client, it.encodeToByteArray()) })
    private val commandContext = CommandContext(
        fingerprint, clientAddress, terminal,
        nick = { profile.nick },
        propose = commandLog::propose,
        pickColor = pickColor,
        show = ::show,
        requestQuit = { isQuitRequested = true },
    )
    private var phase: Phase = Phase.Open
    private var lastProfile = checkNotNull(ChatApi.profileOrNull(fingerprint)) { "a visit is of someone in the chat" }

    private var isProfileFinal = false

    /** How the person looks in the chat, or looked when last seen there, as the chat forgets who has left. */
    val profile: Profile
        get() {
            if (!isProfileFinal) ChatApi.profileOrNull(fingerprint)?.let { lastProfile = it }
            return lastProfile
        }
    private var isQuitRequested = false
    private var isFlooding = false
    private var connectionError: String? = null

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
                phase is Phase.Ending -> LeaveReason.Lost(connectionError)
                else -> null
            }
        }

    /** Whether [close] has freed the client; nothing else may be called after it. */
    val isClosed: Boolean get() = phase == Phase.Closed

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no client.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Ending

    /**
     * Acts on the [chunks] the client sent, even after a hang-up, as what came before still counts; [isEndOfInput]
     * takes effect last. A quit the person asked for then starts, after what they were shown.
     */
    fun processReceived(chunks: List<ByteArray>, isEndOfInput: Boolean) {
        if (isClosed) return
        for (bytes in chunks) {
            if (shouldClose) break
            receive(bytes)
            if (isFlooding) markDropped(DropReason.FLOODING)
        }
        if (isEndOfInput) handleInputEnd()
        if (isQuitRequested && phase == Phase.Open) beginQuit()
    }

    /** Drops the person because the client's [buffer] ran full: a full input is told why, a full output isn't read. */
    fun handleOverflow(buffer: Buffer) {
        when (buffer) {
            Buffer.INPUT -> dropForInputOverflow()
            Buffer.OUTPUT -> markDropped(DropReason.NOT_READING)
        }
    }

    /** Ends the visit because the connection is over, with libssh's [error] if it gave one, unless it ends already. */
    fun endConnection(error: String?) {
        if (phase == Phase.Open || phase == Phase.Quitting) connectionError = error
        end()
    }

    /** Shows the person the [events] of what happened to them, unless they have quit. */
    fun showEvents(events: List<ChatEvent>) {
        if (isProducingOutput) terminal.show(events.map(ChatView::show), Placement.Meanwhile(promptText()))
    }

    /**
     * Keeps how the person looks now for good, as they are about to leave the chat: their key may come in again while
     * this visit still goes on, and what the chat has under it then is another visit's.
     */
    fun rememberProfile() {
        lastProfile = profile
        isProfileFinal = true
    }

    /** Sends what it can of the output, then frees the client. */
    fun close() {
        SshApi.closeNow(client)
        phase = Phase.Closed
    }

    /**
     * Tells the person the server is shutting down, closes, and returns why the visit ended: the reason already
     * decided, such as a quit still waiting for the client, otherwise the shutdown.
     */
    fun shutDown(): LeaveReason {
        val reason = leaveReason ?: LeaveReason.Shutdown // read first, as sending the notice can change it
        show(Notice.ShuttingDown)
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
            is ParsedLine.Message -> commandLog.propose(ChatCommand.Say(fingerprint, line.text))
            is ParsedLine.Command -> line.command.run(line.argument, commandContext)
            is ParsedLine.Misused -> show(line.command.usage())
            is ParsedLine.Unknown -> show(Notice.UnknownCommand(line.word))
        }
    }

    // Every typed line counts, so that a reply, which can be much longer than the line, is no way to flood.
    private inline fun withinMessageLimit(action: () -> Unit) {
        when (floodGuard.check(fingerprint)) {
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

    // Told once, as the server reports a full input once: close sends it.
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

    private fun promptText() = ChatView.show(Prompt(profile))

    private fun beginQuit() {
        SshApi.closeGracefully(client, EXIT_STATUS_OK)
        phase = Phase.Quitting
    }
}
