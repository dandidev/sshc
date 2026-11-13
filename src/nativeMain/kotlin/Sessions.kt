package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.JoinResult
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_REFUSED = 1

/**
 * The visits in progress, and the one home of how a visit begins and ends. One key has one session: a new login
 * closes the old one. Reactor thread only.
 */
internal class Sessions(
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    private val logQueue: LogQueue,
    private val floodCounting: FloodCounting = FloodCounting.PER_KEY,
) {
    private val sessions = mutableMapOf<User, ClientSession>()
    private var sessionsOpened = 0L

    val all: Collection<ClientSession> get() = sessions.values

    /** Lets [client] into the chat, or returns null if the chat refused its name: then it's told, closed and logged. */
    fun open(client: SshClient): ClientSession? {
        when (val result = chat.join(client.fingerprint, client.username)) {
            JoinResult.NameRefused -> {
                val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
                terminal.write(ChatView.show(Notice.NameRefused), Notice.NameRefused.placement)
                logQueue.enqueueDrop(client.clientIp, DropReason.INVALID_NAME)
                client.close(exitStatus = EXIT_STATUS_REFUSED)
                return null
            }
            is JoinResult.Joined -> {
                sessions.remove(result.user)?.closeForNewLogin()
                val session = ClientSession(client, result.user, chat, floodGuard, floodKeyOf(client))
                sessions[result.user] = session
                return session
            }
        }
    }

    /** Returns the session of [user], or null once they have none. */
    fun sessionOrNull(user: User): ClientSession? = sessions[user]

    /** Closes [session] if it's over, logging the drop reason if there is one. */
    fun closeIfOver(session: ClientSession) {
        session.refresh()
        if (!session.shouldClose) return
        session.dropReason?.let { logQueue.enqueueDrop(session.clientIp, it) }
        session.close()
        sessions.remove(session.user)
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
