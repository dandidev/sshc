package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.JoinResult
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_REFUSED = 1

/**
 * The visits in progress, and the one home of how a visit begins and ends. One key has one visit: a new login
 * closes the old one. Reactor thread only.
 */
internal class VisitRegistry(
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    private val logQueue: LogQueue,
    private val floodCounting: FloodCounting = FloodCounting.PER_KEY,
) {
    private val visits = mutableMapOf<User, Visit>()
    private var visitsOpened = 0L

    val all: Collection<Visit> get() = visits.values

    /** Lets [client] into the chat, or returns null if the chat refused its name: then it's told, closed and logged. */
    fun open(client: SshClient): Visit? {
        when (val result = chat.join(client.fingerprint, client.username)) {
            JoinResult.NameRefused -> {
                val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
                terminal.write(ChatView.show(Notice.NameRefused), Notice.NameRefused.placement)
                logQueue.enqueueDrop(client.clientIp, DropReason.INVALID_NAME)
                client.close(exitStatus = EXIT_STATUS_REFUSED)
                return null
            }
            is JoinResult.Joined -> {
                visits.remove(result.user)?.closeForNewLogin()
                val visit = Visit(client, result.user, chat, floodGuard, floodKeyOf(client))
                visits[result.user] = visit
                return visit
            }
        }
    }

    /** Returns the visit of [user], or null once they have none. */
    fun visitOrNull(user: User): Visit? = visits[user]

    /** Closes [visit] if it's over, logging the drop reason if there is one. */
    fun closeIfOver(visit: Visit) {
        visit.refresh()
        if (!visit.shouldClose) return
        visit.dropReason?.let { logQueue.enqueueDrop(visit.clientIp, it) }
        visit.close()
        visits.remove(visit.user)
    }

    // A visit number makes each visit's key its own; the fingerprint alone is the person's.
    private fun floodKeyOf(client: SshClient): String = when (floodCounting) {
        FloodCounting.PER_VISIT -> "${client.fingerprint}#${++visitsOpened}"
        FloodCounting.PER_KEY -> client.fingerprint
    }

    /** Tells every person the server is shutting down, and closes every visit. */
    fun shutDownAll() {
        visits.values.forEach(Visit::shutDown)
        visits.clear()
    }
}
