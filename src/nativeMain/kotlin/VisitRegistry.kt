package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.terminal.Terminal
import kotlin.time.Clock.System.now as wallClockNow

private const val EXIT_STATUS_REFUSED = 1
private const val NO_ERROR = "no error"

/**
 * The visits in progress, and the one home of how a visit begins and ends. It decides nothing about who comes in:
 * it proposes a join to [commandLog] and carries out the [Admission] the chat gives, a visit for someone admitted and
 * a line and a close for someone refused. One key has one visit, as the chat admits a key once. It is also the one
 * home of what follows when a visit ends, whatever the [LeaveReason]: the person leaves the chat as soon as the end is
 * decided, and when the visit is over the log gets its line and the visit is closed. Whatever is random, the newcomer's color, it
 * decides with [pickColor]. Reactor thread only.
 */
internal class VisitRegistry(
    private val chat: Chat,
    private val commandLog: CommandLog,
    private val floodGuard: FloodGuard,
    private val logQueue: LogQueue,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val visits = mutableMapOf<User, Visit>()
    private val leaving = mutableSetOf<Visit>() // the visits whose person has left the chat, which happens once

    val all: Collection<Visit> get() = visits.values

    /**
     * Asks the chat to let [client] in and starts its visit, or returns null if the chat refuses: then the client is
     * told why, closed and logged.
     */
    fun open(client: SshClient): Visit? {
        val admission = checkNotNull(commandLog.propose(ChatCommand.Join(client.fingerprint, client.username, pickColor()))) {
            "a join is answered"
        }
        when (admission) {
            is Admission.Admitted -> {}
            Admission.NameNotAllowed -> return refuse(client, Notice.NameRefused, DropReason.INVALID_NAME)
            Admission.AlreadyIn -> return refuse(client, Notice.AlreadyLoggedIn, DropReason.ALREADY_LOGGED_IN)
            is Admission.NickTaken -> return refuse(client, Notice.NameTaken(admission.nick), DropReason.NAME_TAKEN)
        }
        val user = checkNotNull(chat.userOrNull(client.fingerprint)) { "the local log applies a join at once" }
        val visit = Visit(client, user, commandLog, floodGuard, pickColor)
        visits[user] = visit
        return visit
    }

    /** Returns the visit of [user], or null once they have none. */
    fun visitOrNull(user: User): Visit? = visits[user]

    /**
     * Sees what has become of [visit]. Once its end is decided, the person leaves the chat, at once, though a quit
     * still waits for the client to close the connection. When the visit is over, the log gets its line, a drop or a
     * lost connection, and the visit is closed.
     */
    fun closeIfOver(visit: Visit) {
        visit.refresh()
        val ending = visit.ending ?: return
        if (leaving.add(visit)) commandLog.propose(ChatCommand.LeaveChat(visit.user.fingerprint))
        if (!visit.shouldClose) return
        when (ending) {
            LeaveReason.Quit -> {}
            is LeaveReason.Dropped -> logQueue.enqueueDrop(visit.clientIp, ending.reason)
            is LeaveReason.Lost -> logQueue.enqueue("${wallClockNow()};Lost;${visit.clientIp};${toLogField(ending.error ?: NO_ERROR)}")
        }
        visit.close()
        visits.remove(visit.user)
        leaving -= visit
    }

    // Tells the client why it was refused, logs it, and closes it; there is no visit.
    private fun refuse(client: SshClient, notice: Notice, reason: DropReason): Visit? {
        val terminal = Terminal(output = { client.enqueue(it.encodeToByteArray()) })
        terminal.write(ChatView.show(notice), notice.placement)
        logQueue.enqueueDrop(client.clientIp, reason)
        client.close(exitStatus = EXIT_STATUS_REFUSED)
        return null
    }

    /** Tells every person the server is shutting down, and closes every visit. */
    fun shutDownAll() {
        visits.values.forEach(Visit::shutDown)
        visits.clear()
        leaving.clear()
    }
}
