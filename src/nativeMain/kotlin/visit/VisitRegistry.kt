package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.commandlog.CommandLog
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshApi
import io.github.dandidev.sshc.terminal.Terminal
import io.github.dandidev.sshc.view.ChatView
import io.github.dandidev.sshc.view.Notice

private const val EXIT_STATUS_REFUSED = 1
private const val NO_ERROR = "no error"

/**
 * The visits in progress, and the one home of how a visit begins and ends. It decides nothing about who comes in:
 * it proposes a join to [commandLog] and carries out the [Admission] the chat gives, a visit for someone admitted and
 * a line and a close for someone refused. One key has one visit, as the chat admits a key once. It is also the one
 * home of what follows when a visit ends, whatever the [LeaveReason]: [end] writes the log's line, has the person
 * leave the chat and closes the visit; at a shutdown only the line and the close, see [shutDownAll]. Whatever is
 * random, the newcomer's color, it decides with [pickColor]. Reactor thread only.
 */
internal class VisitRegistry(
    private val commandLog: CommandLog,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val visits = linkedMapOf<ClientId, Visit>()
    private val visitsByFingerprint = mutableMapOf<Fingerprint, Visit>() // the same visits, for the chat's events

    val all: Collection<Visit> get() = visits.values

    /**
     * Asks the chat to let [client] in and starts its visit, or returns null if the chat refuses: then the client is
     * told why and closed. The answer of the chat is logged either way.
     */
    fun openOrNull(client: Client): Visit? {
        val fingerprint = Fingerprint(client.keyFingerprint)
        val admission = commandLog.propose(ChatCommand.Join(fingerprint, client.username.toText(), pickColor()))
        check(admission is Admission) { "a join is answered with an admission" }
        logAdmission(client, admission)
        when (admission) {
            is Admission.Admitted -> {}
            Admission.NickNotAllowed -> return refuse(client.id, Notice.NickNotAllowed)
            Admission.AlreadyIn -> return refuse(client.id, Notice.AlreadyLoggedIn)
            is Admission.NickTaken -> return refuse(client.id, Notice.NickTaken(admission.nick))
        }
        val visit = Visit(client.id, client.address, fingerprint, commandLog, floodGuard, pickColor)
        visits[client.id] = visit
        visitsByFingerprint[fingerprint] = visit
        return visit
    }

    /** Returns the visit of the person in the chat with the key [fingerprint], or null if there is none. */
    fun visitOrNull(fingerprint: Fingerprint): Visit? = visitsByFingerprint[fingerprint]

    /** Returns the visit on [client], or null if it has none, as when the chat refused it, or none any more. */
    fun visitOrNull(client: ClientId): Visit? = visits[client]

    /** Ends [visit] for [leaveReason]: the log gets its line, the person leaves the chat and the visit is closed. */
    fun end(visit: Visit, leaveReason: LeaveReason) {
        logLeave(visit, leaveReason) // while the chat still knows the nick
        commandLog.propose(ChatCommand.LeaveChat(visit.fingerprint))
        visit.close(leaveReason)
        visits.remove(visit.client)
        visitsByFingerprint.remove(visit.fingerprint)
    }

    // Tells the client why it was refused, and closes it; there is no visit.
    private fun refuse(client: ClientId, notice: Notice): Visit? {
        val terminal = Terminal(output = { SshApi.send(client, it.encodeToByteArray()) })
        terminal.show(ChatView.show(notice), notice.placement)
        SshApi.closeNow(client, exitStatus = EXIT_STATUS_REFUSED)
        return null
    }

    /**
     * Tells every person the server is shutting down, closes every visit and logs that each ended with it. Nobody is
     * made to leave the chat, as it ends with the server.
     */
    fun shutDownAll() {
        for (visit in visits.values) {
            visit.shutDown()
            logLeave(visit, LeaveReason.Shutdown)
        }
        visits.clear()
        visitsByFingerprint.clear()
    }

    private fun logAdmission(client: Client, admission: Admission) {
        fun refused(why: String) = "refused, username ${quoted(client.username.toBytes())}: $why"
        val message = when (admission) {
            is Admission.Admitted -> "accepted"
            Admission.NickNotAllowed -> refused("nick not allowed")
            Admission.AlreadyIn -> refused("already in")
            is Admission.NickTaken -> refused("nick taken")
        }
        Log.info(
            VisitLogEvent.JOIN,
            message,
            address = client.address,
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
            VisitLogEvent.LEAVE,
            why,
            address = visit.clientAddress,
            fingerprint = visit.fingerprint.text,
            nick = visit.profile.nick,
        )
    }
}
