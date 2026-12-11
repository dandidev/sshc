package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.decodeCommandOrNull

/**
 * The club as this node holds it: a club in memory that is changed only by the bytes of the commands the log has put in
 * order, so that every node's replica is the same. A command that can't be read is skipped and told to [note], on every
 * node alike; no nick starts with [reservedFirst]. Reactor thread only.
 */
internal class ClubReplica(
    private val reservedFirst: Char,
    private val note: (String) -> Unit,
) {
    private var club = Club()

    /** Applies the command that [bytes] spell. */
    fun apply(bytes: ByteArray) {
        val command = decodeCommandOrNull(bytes, reservedFirst)
        if (command == null) note("skipped a command of the log that can't be read") else club.apply(command)
    }

    /** Returns what the club has said and hasn't been taken, as [Club.takeEvents] does. */
    fun takeEvents(): Map<Presence, List<ClubEvent>> = club.takeEvents()

    /** Returns the club as bytes, as [Club.snapshot] does. */
    fun snapshot(): ByteArray = club.snapshot()

    /** Takes the club that the snapshot [state] holds in place of its own. */
    fun restore(state: ByteArray) {
        // A snapshot that can't be read is a fault of this program, as only it writes them: it can't go on without the club.
        club = checkNotNull(Club.restoredOrNull(state, reservedFirst)) { "a snapshot of the club can't be read" }
    }
}
