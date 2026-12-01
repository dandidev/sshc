package io.github.dandidev.sshc.visitlog

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.Renaming
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.ssh.RawUsername

private const val NO_ERROR = "no error"

/**
 * What the log is told of one person's visit, and the one home of those words: whether they came in, each wish for
 * another nick, and why they left. [address] is the client's and [fingerprint] the person's key, which every line
 * carries. Reactor thread only.
 */
internal class VisitLog(
    private val address: String,
    private val fingerprint: Fingerprint,
) {
    /** Writes what the chat made of the wish to come in; a refusal quotes the [username] it came with. */
    fun joined(admission: Admission, username: RawUsername) {
        fun refused(why: String) = "refused, username ${quoted(username.toBytes())}: $why"
        val message = when (admission) {
            is Admission.Admitted -> "accepted"
            is Admission.NickNotAllowed -> refused("nick not allowed")
            Admission.AlreadyIn -> refused("already in")
            is Admission.NickTaken -> refused("nick taken")
        }
        write(VisitLogEvent.JOIN, message, nick = (admission as? Admission.Admitted)?.nick)
    }

    /** Writes what became of a wish for [wantedNick], with the nick the person had when the chat decided. */
    fun renamed(wantedNick: String, renaming: Renaming) {
        fun refused(why: String) = "not changed to ${quoted(wantedNick)}: $why"
        val message = when (renaming) {
            is Renaming.Renamed -> "changed to ${quoted(renaming.newNick)}"
            is Renaming.NickTaken -> refused("nick taken")
            is Renaming.NickNotAllowed -> refused("nick not allowed")
            is Renaming.Unchanged -> refused("unchanged")
        }
        write(VisitLogEvent.NICK, message, nick = renaming.oldNick)
    }

    /** Writes that the person, called [nick] then, left for [leaveReason]. */
    fun left(leaveReason: LeaveReason, nick: String) {
        val why = when (leaveReason) {
            LeaveReason.Quit -> "quit"
            is LeaveReason.Dropped -> "dropped, ${leaveReason.reason.words}"
            // libssh can repeat what the client sent
            is LeaveReason.Lost -> "connection lost (${leaveReason.error?.let { quoted(it) } ?: NO_ERROR})"
            LeaveReason.Shutdown -> "server shutdown"
        }
        write(VisitLogEvent.LEAVE, why, nick)
    }

    private fun write(event: VisitLogEvent, message: String, nick: String?) {
        Log.info(event, message, address = address, fingerprint = fingerprint.text, nick = nick)
    }
}
