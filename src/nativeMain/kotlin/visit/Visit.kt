package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.command.CommandContext
import io.github.dandidev.sshc.command.ParsedLine
import io.github.dandidev.sshc.command.parseLine
import io.github.dandidev.sshc.commandlog.CommandLog
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApi
import io.github.dandidev.sshc.terminal.Placement
import io.github.dandidev.sshc.terminal.Terminal
import io.github.dandidev.sshc.view.ChatView
import io.github.dandidev.sshc.view.Notice
import io.github.dandidev.sshc.view.Prompt

private const val EXIT_STATUS_OK = 0

/**
 * One person's visit over one connection, joining the [client], its [terminal] and the person's key, [fingerprint]. What
 * the client does that ends the visit it answers with the [LeaveReason]; what follows from it is for whoever holds the
 * visit, which gives it nothing more. What changes the chat goes to [commandLog]. Messages pass the [floodGuard] under
 * the user's key, so a new login doesn't start with a fresh allowance. Reactor thread only.
 */
internal class Visit(
    val client: ClientId,
    /** The client's address and port, for the log. */
    val clientAddress: String,
    val fingerprint: Fingerprint,
    private val commandLog: CommandLog,
    private val floodGuard: FloodGuard,
    pickColor: () -> NickColor,
) {
    private val terminal = Terminal(output = { SshApi.send(client, it.encodeToByteArray()) })
    private val commandContext = CommandContext(
        fingerprint, clientAddress, terminal,
        propose = commandLog::propose,
        pickColor = pickColor,
        show = ::show,
    )

    /** How the person looks in the chat now. Only for as long as they are in it: reading it later is a fault. */
    val profile: Profile
        get() = checkNotNull(ChatApi.profileOrNull(fingerprint)) { "only someone in the chat has a profile" }

    /**
     * Acts on the [chunks] the client sent, and returns why the visit ends as soon as something ends it, leaving the
     * rest alone, or null if it goes on; [isEndOfInput] takes effect last.
     */
    fun processReceived(chunks: List<ByteArray>, isEndOfInput: Boolean): LeaveReason? {
        for (bytes in chunks) {
            receive(bytes)?.let { return it }
        }
        return if (isEndOfInput) handleInputEnd() else null
    }

    /**
     * Returns the drop that follows from the client's [buffer] having run full: a full input is told why, a full output
     * isn't read.
     */
    fun handleOverflow(buffer: Buffer): LeaveReason = when (buffer) {
        Buffer.INPUT -> dropForInputOverflow()
        Buffer.OUTPUT -> LeaveReason.Dropped(DropReason.NOT_READING)
    }

    /** Shows the person the [events] of what happened to them. */
    fun showEvents(events: List<ChatEvent>) {
        terminal.show(events.map(ChatView::show), Placement.Meanwhile(promptText()))
    }

    /**
     * Sends what it can of the output, then frees the client at once, with exit status 0 if [leaveReason] is a quit; a
     * connection that is over is freed already.
     */
    fun close(leaveReason: LeaveReason) {
        SshApi.closeNow(client, exitStatus = EXIT_STATUS_OK.takeIf { leaveReason == LeaveReason.Quit })
    }

    /** Tells the person the server is shutting down, and closes. */
    fun shutDown() {
        show(Notice.ShuttingDown)
        close(LeaveReason.Shutdown)
    }

    // Enter moved the cursor to a new line, so that line gets a prompt: one per call, however many lines
    // the bytes hold. A line that ends the visit stops the rest, and gets none.
    private fun receive(bytes: ByteArray): LeaveReason? {
        val typed = terminal.read(bytes)
        for (line in typed.lines) {
            withinMessageLimit { handle(parseLine(line)) }?.let { return it }
        }
        if (typed.hasLineEnd) terminal.showPrompt(promptText())
        return null
    }

    // Returns why the line ends the visit, or null if it doesn't.
    private fun handle(line: ParsedLine): LeaveReason? {
        when (line) {
            is ParsedLine.Message -> commandLog.propose(ChatCommand.Say(fingerprint, line.text))
            is ParsedLine.Command -> {
                line.command.run(line.argument, commandContext)
                return if (line.command.endsVisit) LeaveReason.Quit else null
            }
            is ParsedLine.Misused -> show(line.command.usage())
            is ParsedLine.Unknown -> show(Notice.UnknownCommand(line.word))
        }
        return null
    }

    // Every typed line counts, so that a reply, which can be much longer than the line, is no way to flood.
    private inline fun withinMessageLimit(action: () -> LeaveReason?): LeaveReason? =
        when (floodGuard.check(fingerprint)) {
            FloodGuard.Verdict.Allowed -> action()
            FloodGuard.Verdict.Refused -> {
                show(Notice.TooManyMessages)
                null
            }
            FloodGuard.Verdict.Flooding -> {
                show(Notice.Flooding)
                LeaveReason.Dropped(DropReason.FLOODING)
            }
        }

    // The person won't send anything more: for them, that's the same as a quit.
    private fun handleInputEnd(): LeaveReason {
        // So that what the client prints next doesn't follow the prompt.
        terminal.show(emptyList(), Placement.Last)
        return LeaveReason.Quit
    }

    // Told once, as the server reports a full input once: close sends it.
    private fun dropForInputOverflow(): LeaveReason {
        show(Notice.InputOverflow)
        return LeaveReason.Dropped(DropReason.INPUT_OVERFLOW)
    }

    private fun show(notice: Notice) = terminal.show(ChatView.show(notice), notice.placement)

    private fun promptText() = ChatView.show(Prompt(profile))
}
