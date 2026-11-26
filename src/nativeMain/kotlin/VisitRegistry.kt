package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.terminal.Terminal

private const val EXIT_STATUS_REFUSED = 1
private const val NO_ERROR = "no error"

/**
 * The visits in progress, and the one home of how a visit begins and ends. It decides nothing about who comes in:
 * it proposes a join to [commandLog] and carries out the [Admission] the chat gives, a visit for someone admitted and
 * a line and a close for someone refused. One key has one visit, as the chat admits a key once. It is also the one
 * home of what follows when a visit ends, whatever the [LeaveReason]: the person leaves the chat as soon as the end is
 * decided, and when the visit is over the log gets its line and the visit is closed; at a shutdown only the line and the
 * close, see [shutDownAll]. Whatever is random, the newcomer's color, it decides with [pickColor]. Reactor thread only.
 */
internal class VisitRegistry(
    private val chat: Chat,
    private val commandLog: CommandLog,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val visits = mutableMapOf<User, Visit>()
    private val visitsOfClients = mutableMapOf<ClientConnection, Visit>() // the same visits, for the server's events
    private val leaving = mutableSetOf<Visit>() // the visits whose person has left the chat, which happens once

    val all: Collection<Visit> get() = visits.values

    /**
     * Asks the chat to let [client] in and starts its visit, or returns null if the chat refuses: then the client is
     * told why and closed. The answer of the chat is logged either way.
     */
    fun openOrNull(client: ClientConnection): Visit? {
        val admission = commandLog.propose(ChatCommand.Join(client.keyFingerprint, client.sshUsername.toText(), pickColor()))
        check(admission is Admission) { "a join is answered with an admission" }
        logAdmission(client, admission)
        when (admission) {
            is Admission.Admitted -> {}
            Admission.NickNotAllowed -> return refuse(client, Notice.NickNotAllowed)
            Admission.AlreadyIn -> return refuse(client, Notice.AlreadyLoggedIn)
            is Admission.NickTaken -> return refuse(client, Notice.NickTaken(admission.nick))
        }
        val user = checkNotNull(chat.userOrNull(client.keyFingerprint)) { "the local log applies a join at once" }
        val visit = Visit(client, user, commandLog, floodGuard, pickColor)
        visits[user] = visit
        visitsOfClients[client] = visit
        return visit
    }

    /** Returns the visit of [user], or null once they have none. */
    fun visitOrNull(user: User): Visit? = visits[user]

    /** Returns the visit on [client], or null if it has none, as when the chat refused it, or none any more. */
    fun visitOrNull(client: ClientConnection): Visit? = visitsOfClients[client]

    /**
     * Sees what has become of [visit]. Once its end is decided, the person leaves the chat, at once, though a quit
     * still waits for the client to close the connection. When the visit is over, the log gets its line and the visit
     * is closed.
     */
    fun closeIfOver(visit: Visit) {
        val leaveReason = visit.leaveReason ?: return
        if (leaving.add(visit)) commandLog.propose(ChatCommand.LeaveChat(visit.user.fingerprint))
        if (!visit.shouldClose) return
        logLeave(visit, leaveReason)
        visit.close()
        visits.remove(visit.user)
        visitsOfClients.values.remove(visit)
        leaving -= visit
    }

    // Tells the client why it was refused, and closes it; there is no visit.
    private fun refuse(client: ClientConnection, notice: Notice): Visit? {
        val terminal = Terminal(output = { client.queue(it.encodeToByteArray()) })
        terminal.show(ChatView.show(notice), notice.placement)
        client.closeNow(exitStatus = EXIT_STATUS_REFUSED)
        return null
    }

    /**
     * Tells every person the server is shutting down, closes every visit and logs why each ended. Nobody is made to
     * leave the chat, as it ends with the server.
     */
    fun shutDownAll() {
        for (visit in visits.values) {
            logLeave(visit, visit.shutDown())
        }
        visits.clear()
        visitsOfClients.clear()
        leaving.clear()
    }

    private fun logAdmission(client: ClientConnection, admission: Admission) {
        fun refused(why: String) = "refused, username ${quoted(client.sshUsername.toBytes())}: $why"
        val message = when (admission) {
            is Admission.Admitted -> "accepted"
            Admission.NickNotAllowed -> refused("nick not allowed")
            Admission.AlreadyIn -> refused("already in")
            is Admission.NickTaken -> refused("nick taken")
        }
        Log.info(
            ProgramLogEvent.JOIN,
            message,
            address = client.clientAddress,
            fingerprint = client.keyFingerprint,
            nick = (admission as? Admission.Admitted)?.nick,
        )
    }

    private fun logLeave(visit: Visit, leaveReason: LeaveReason) {
        val why = when (leaveReason) {
            LeaveReason.Quit -> "quit"
            is LeaveReason.Dropped -> "dropped, ${leaveReason.reason.words}"
            // libssh can repeat what the client sent
            is LeaveReason.Lost -> "connection lost (${leaveReason.error?.let { quoted(it) } ?: NO_ERROR})"
            LeaveReason.Shutdown -> "server shutdown"
        }
        Log.info(
            ProgramLogEvent.LEAVE,
            why,
            address = visit.clientAddress,
            fingerprint = visit.user.fingerprint,
            nick = visit.user.profile.nick,
        )
    }
}
