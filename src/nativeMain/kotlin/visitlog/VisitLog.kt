package io.github.dandidev.sshc.visitlog

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickRefusal
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.text.Text

private const val NO_ERROR = "no error"
private const val NICK_NOT_ALLOWED = "nick not allowed"

/**
 * What the log is told of one person's visit, and the one home of those words: whether they came in, each wish for
 * another nick, and why they left. [address] is the client's and [fingerprint] the person's key, which every line
 * carries. Reactor thread only.
 */
internal class VisitLog(
    private val address: String,
    private val fingerprint: Fingerprint,
) {
    /** Writes that the club let the person in, as [welcome] tells. */
    fun welcomed(welcome: ClubEvent.Welcome) {
        write(VisitLogEvent.JOIN, "accepted", nick = welcome.profile.nick)
    }

    /** Writes that the club refused the person for [refusal]; it quotes the [username] the person came with. */
    fun refused(refusal: JoinRefusal, username: Text) {
        val why = when (refusal) {
            JoinRefusal.AlreadyIn -> "already in"
            is JoinRefusal.NickTaken -> "nick taken"
        }
        writeRefusal(username, why)
    }

    /** Writes that the person was refused before the club was asked, as their [username] is no nick. */
    fun refusedName(username: Text) {
        writeRefusal(username, NICK_NOT_ALLOWED)
    }

    /** Writes that the club didn't answer the join in time, of the person who came with [username]. */
    fun joinTimedOut(username: Text) {
        writeRefusal(username, DropReason.NO_ANSWER.words)
    }

    /** Writes that the join of the person who came with [username] was given up for [why] before the club answered. */
    fun joinAbandoned(username: Text, why: String) {
        write(VisitLogEvent.JOIN, "abandoned, username ${Log.quoted(username)}: $why", nick = null)
    }

    /** Writes that the person's wish for another nick was granted, as [change] tells. */
    fun renamed(change: ClubEvent.Renamed) {
        write(VisitLogEvent.NICK, "changed to ${Log.quoted(change.profile.nick.toString())}", nick = change.oldNick)
    }

    /** Writes that the person's wish for another nick was refused, as [refusal] tells. */
    fun renameRefused(refusal: ClubEvent.NickRefused) {
        val why = when (refusal.refusal) {
            NickRefusal.Taken -> "nick taken"
            NickRefusal.Unchanged -> "unchanged"
        }
        writeRenameRefusal(refusal.oldNick, Log.quoted(refusal.wantedNick.toString()), why)
    }

    /** Writes that the wish of the person called [nick] for [wantedNick] was refused before the club was asked, as it is no nick. */
    fun renameNotAllowed(nick: Nick, wantedNick: Text) {
        writeRenameRefusal(nick, Log.quoted(wantedNick), NICK_NOT_ALLOWED)
    }

    /** Writes that the person, called [nick] then, left for [leaveReason]. */
    fun left(leaveReason: LeaveReason, nick: Nick) {
        val why = when (leaveReason) {
            LeaveReason.Quit -> "quit"
            is LeaveReason.Dropped -> "dropped, ${leaveReason.reason.words}"
            // libssh can repeat what the client sent
            is LeaveReason.Lost -> "connection lost (${leaveReason.error?.let { Log.quoted(it) } ?: NO_ERROR})"
            LeaveReason.Shutdown -> "server shutdown"
        }
        write(VisitLogEvent.LEAVE, why, nick)
    }

    private fun writeRenameRefusal(nick: Nick, quotedWantedNick: String, why: String) {
        write(VisitLogEvent.NICK, "not changed to $quotedWantedNick: $why", nick)
    }

    private fun writeRefusal(username: Text, why: String) {
        write(VisitLogEvent.JOIN, "refused, username ${Log.quoted(username)}: $why", nick = null)
    }

    private fun write(event: VisitLogEvent, message: String, nick: Nick?) {
        Log.info(event, message, address = address, fingerprint = fingerprint.text, nick = nick?.toString())
    }
}
