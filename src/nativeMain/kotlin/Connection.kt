package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.CRLF
import io.github.dandidev.sshc.chat.ChatSession
import io.github.dandidev.sshc.ssh.ClientOverflow
import io.github.dandidev.sshc.ssh.SshClient

private const val EXIT_STATUS_OK = 0

/**
 * One established connection: what its client sends goes to the chat, and the chat's output to the client.
 *
 * It's the boundary between the [client] and the [chat]: it hands the client's input to the chat, has
 * the client send what the chat queued, and decides when the connection ends and why: a quit, a rule the
 * client broke, or the client being gone. How SSH carries all of it stays in the [client].
 * Reactor thread only.
 */
internal class Connection(
    private val client: SshClient,
    private val chat: ChatSession,
) {
    /** Where the connection stands: each phase allows only what makes sense in it. */
    private sealed interface Phase {
        /** The user chats. */
        data object Open : Phase

        /** The user quit: the client was told, and closes the connection itself. */
        data object Quitting : Phase

        /** The reactor is to close the connection, for [dropReason] if the server throws the client out. */
        data class Ending(val dropReason: DropReason?) : Phase

        /** The client is freed, so nothing may touch it. */
        data object Closed : Phase
    }

    private var phase: Phase = Phase.Open

    /** The client's numeric address. */
    val clientIp: String get() = client.clientIp

    /** Whether the reactor is to close the connection, or already has: either way, it's done with it. */
    val shouldClose: Boolean get() = phase is Phase.Ending || phase == Phase.Closed

    /** Why the server is throwing this client out, if it is. */
    val dropReason: DropReason? get() = (phase as? Phase.Ending)?.dropReason

    /** Whether [close] has freed the client, after which nothing else may be called. */
    val isClosed: Boolean get() = phase == Phase.Closed

    // While quitting, the exit status is sent, and output would only follow it; once closed, there's no client.
    private val isProducingOutput: Boolean get() = phase == Phase.Open || phase is Phase.Ending

    /** Puts the user in the chat, which settles their final nick and queues the welcome. */
    fun joinChat() = chat.join()

    /**
     * Brings the state up to date, once per round. A lost client gives no other sign, so it has to be
     * checked for. A user who quit is gone from the chat, even while the connection closes.
     */
    fun refresh() {
        if ((phase == Phase.Open || phase == Phase.Quitting) && client.hasEnded) end()
        if (shouldClose || chat.isQuitRequested) chat.leave()
    }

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
            chat.receive(bytes)
            if (chat.isFlooding) markDropped(DropReason.FLOODING)
        }
        if (received.hasEnded) chat.handleInputEnd()
    }

    /** Turns the user's waiting events into output, unless the user has quit. */
    fun deliverEvents() {
        if (isProducingOutput) chat.deliver()
    }

    /**
     * Has the client send what it can of the output. The only way output leaves, and it must run outside
     * the handling of input: see [enqueueOutput]. Once the user quit and their output is out, the client
     * is told.
     */
    fun sendOutput() {
        if (!isProducingOutput) return
        client.send()
        if (client.overflow == ClientOverflow.OUTPUT) markDropped(DropReason.NOT_READING)
        if (chat.isQuitRequested && phase == Phase.Open) {
            if (client.hasEnded) end() else beginQuit()
        }
    }

    /**
     * Queues [text] for the next [sendOutput]. It never sends by itself: sending runs libssh's poll, which
     * can bring more input while this connection is in the middle of handling it.
     */
    fun enqueueOutput(text: String) = client.enqueue(text.encodeToByteArray())

    /** Has the client send what it can of the output, then frees it. */
    fun close() {
        client.close()
        phase = Phase.Closed
    }

    // Told once, however much more arrives: close sends it.
    private fun dropForInputOverflow() {
        enqueueOutput("${DropReason.INPUT_OVERFLOW.userMessage}$CRLF")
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
