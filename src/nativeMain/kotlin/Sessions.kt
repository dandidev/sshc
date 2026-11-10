package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.JoinResult
import io.github.dandidev.sshc.chat.Member
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_REFUSED = 1

/**
 * The visits in progress: it starts one for each client that logged in, and ends each one that is over.
 *
 * It exists so that how a visit begins and ends has one home: a client becomes a member of the [chat] with
 * a session, or is refused for its name; a session that is over is logged with its reason, if it broke a
 * rule, and closed. The flood guard counts each session apart or each key as one, as [floodCounting] says.
 * The loop only says when. Reactor thread only.
 */
internal class Sessions(
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    private val logQueue: LogQueue,
    private val floodCounting: FloodCounting = FloodCounting.PER_SESSION,
) {
    private val sessions = mutableMapOf<Member, ClientSession>()
    private var sessionsOpened = 0L

    /** Every session in progress. */
    val all: Collection<ClientSession> get() = sessions.values

    /**
     * Lets [client] into the chat and returns its session, or returns null if the chat refused its name:
     * then the client is told why, closed with exit status 1, and logged.
     */
    fun open(client: SshClient): ClientSession? {
        when (val result = chat.join(client.fingerprint, client.username)) {
            JoinResult.NameRefused -> {
                Terminal(output = { client.enqueue(it.encodeToByteArray()) }).writeLine(INVALID_NAME_NOTICE)
                logQueue.enqueueDrop(client.clientIp, DropReason.INVALID_NAME)
                client.close(exitStatus = EXIT_STATUS_REFUSED)
                return null
            }
            is JoinResult.Joined -> {
                val session = ClientSession(client, result.member, chat, floodGuard, floodKeyOf(client))
                sessions[result.member] = session
                return session
            }
        }
    }

    /** The session of [member], or null if they have none any more. */
    fun sessionOrNull(member: Member): ClientSession? = sessions[member]

    /** Brings [session] up to date, and if it's over, logs why if the person broke a rule, and closes it. */
    fun closeIfOver(session: ClientSession) {
        session.refresh()
        if (!session.shouldClose) return
        session.dropReason?.let { logQueue.enqueueDrop(session.clientIp, it) }
        session.close()
        sessions.remove(session.member)
    }

    // A session number makes each session's key its own; the fingerprint alone is the person's.
    private fun floodKeyOf(client: SshClient): String = when (floodCounting) {
        FloodCounting.PER_SESSION -> "${client.fingerprint}#${++sessionsOpened}"
        FloodCounting.PER_KEY -> client.fingerprint
    }

    /** Tells every person the server is shutting down, and closes every session. */
    fun shutDownAll() {
        sessions.values.forEach(ClientSession::shutDown)
        sessions.clear()
    }
}
