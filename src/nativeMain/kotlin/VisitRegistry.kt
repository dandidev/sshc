package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickPolicy
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_REFUSED = 1

/**
 * The visits in progress, and the one home of how a visit begins and ends. One key has one visit: a new login
 * closes the old one. It proposes the joins to [commandLog] and reads the users from [chat]; whatever is random,
 * the newcomer's color, it decides with [pickColor]. Reactor thread only.
 */
internal class VisitRegistry(
    private val chat: Chat,
    private val commandLog: CommandLog,
    private val floodGuard: FloodGuard,
    private val logQueue: LogQueue,
    private val floodCounting: FloodCounting = FloodCounting.PER_KEY,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val visits = mutableMapOf<User, Visit>()
    private var visitsOpened = 0L

    val all: Collection<Visit> get() = visits.values

    /**
     * Lets [client] into the chat, or returns null if its name is refused: then it's told, closed and logged. A
     * join with the same key takes the user over from the old visit, which is closed.
     */
    fun open(client: SshClient): Visit? {
        if (!NickPolicy.isValidName(client.username)) {
            refuseName(client)
            return null
        }
        val joinId = "${client.fingerprint}#${++visitsOpened}"
        commandLog.propose(ChatCommand.Join(client.fingerprint, client.username, joinId, pickColor()))
        val user = checkNotNull(chat.userOrNull(client.fingerprint)) { "the local log applies a join at once" }
        visits.remove(user)?.closeForNewLogin()
        val visit = Visit(client, user, joinId, commandLog, floodGuard, floodKeyOf(client, joinId), pickColor)
        visits[user] = visit
        return visit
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

    private fun refuseName(client: SshClient) {
        val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
        terminal.write(ChatView.show(Notice.NameRefused), Notice.NameRefused.placement)
        logQueue.enqueueDrop(client.clientIp, DropReason.INVALID_NAME)
        client.close(exitStatus = EXIT_STATUS_REFUSED)
    }

    // The join's id is the visit's own; the fingerprint alone is the person's.
    private fun floodKeyOf(client: SshClient, joinId: String): String = when (floodCounting) {
        FloodCounting.PER_VISIT -> joinId
        FloodCounting.PER_KEY -> client.fingerprint
    }

    /** Tells every person the server is shutting down, and closes every visit. */
    fun shutDownAll() {
        visits.values.forEach(Visit::shutDown)
        visits.clear()
    }
}
