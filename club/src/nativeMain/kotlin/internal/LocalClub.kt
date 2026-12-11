package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.JoinRefusal
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.NickRefusal
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.node.NodeId

// How many of its last messages #main keeps, to show to whoever joins.
internal const val MAIN_ROOM_HISTORY_MESSAGES = 20

/**
 * The club held in memory: its users, its room and what needs all of them to be decided (whether a key is in, whether
 * a nick is free). Whether a name is a nick at all its sender has checked. [apply] is the only way to change it, and
 * [snapshot] and [restoredOrNull] carry it whole to another club. Reactor thread only.
 */
internal class LocalClub : Club {
    private val mainRoom = Room(historyMessages = MAIN_ROOM_HISTORY_MESSAGES)
    private val users = mutableMapOf<Presence, User>() // one user for each presence, and one for each key
    private val outbox = Outbox()

    override fun takeEvents(): Map<Presence, List<ClubEvent>> = outbox.takeAll()

    override fun snapshot(): ByteArray = ClubSnapshotCodec.encode(
        ClubState(users.values.map { SnapshotUser(it.presence, it.fingerprint, it.profile) }, mainRoom.history),
    )

    override fun apply(command: ClubCommand) {
        when (command) {
            is ClubCommand.Join -> admit(command)
            is ClubCommand.Say -> users[command.presence]?.let { say(it, command.text) }
            is ClubCommand.ChangeNick -> users[command.presence]?.let { changeNick(it, command.wantedNick) }
            is ClubCommand.ChangeColor -> users[command.presence]?.let { changeColor(it, command.color) }
            is ClubCommand.LeaveClub -> users[command.presence]?.let(::leave)
            is ClubCommand.NodeRestarted -> endEarlierRuns(command)
            is ClubCommand.NodeLost -> removeMachine(command.node)
        }
    }

    // The one place that decides who comes in: a key that is in the club already and a nick that is taken are refused,
    // in that order; anyone else is a new user, welcomed, and announced to the others.
    private fun admit(command: ClubCommand.Join) {
        val nick = command.wantedNick
        val refusal = when {
            command.presence in users || users.values.any { it.fingerprint == command.fingerprint } -> JoinRefusal.AlreadyIn
            isTaken(nick) -> JoinRefusal.NickTaken(nick)
            else -> null
        }
        if (refusal != null) {
            outbox.post(command.presence, ClubEvent.JoinRefused(refusal))
            return
        }
        val user = User(command.presence, command.fingerprint, Profile(nick, command.color), outbox)
        users[command.presence] = user
        user.post(ClubEvent.Welcome(user.profile))
        mainRoom.join(user)
    }

    private fun say(user: User, text: String) {
        mainRoom.say(user, text)
        user.post(ClubEvent.MessageSaid)
    }

    // The person's own nick is no one else's, so they may change its case; asking for the same one changes nothing.
    private fun changeNick(user: User, wantedNick: Nick) {
        val old = user.profile.nick
        val refusal = when {
            isTaken(wantedNick, asker = user) -> NickRefusal.Taken
            wantedNick == old -> NickRefusal.Unchanged
            else -> null
        }
        if (refusal != null) {
            user.post(ClubEvent.NickRefused(old, wantedNick, refusal))
            return
        }
        user.profile = user.profile.copy(nick = wantedNick)
        user.post(ClubEvent.Renamed(old, user.fingerprint, user.profile))
        mainRoom.announce(ClubEvent.NickChanged(old, user.fingerprint, user.profile), except = user)
    }

    private fun changeColor(user: User, color: NickColor) {
        user.profile = user.profile.copy(color = color)
        user.post(ClubEvent.ColorChanged(user.profile))
    }

    private fun leave(user: User) {
        users.remove(user.presence)
        mainRoom.leave(user)
        outbox.discard(user.presence) // someone gone is shown nothing more
    }

    // The connections of the earlier runs of a machine are gone with them: their people leave, as if each had quit.
    private fun endEarlierRuns(command: ClubCommand.NodeRestarted) {
        users.values.filter { it.presence.node == command.node && it.presence.run != command.run }.forEach(::leave)
    }

    // A machine taken for gone takes its people with it; each is told, after everything else, that they are out.
    private fun removeMachine(node: NodeId) {
        for (user in users.values.filter { it.presence.node == node }) {
            leave(user)
            outbox.post(user.presence, ClubEvent.Removed)
        }
    }

    // Takes [state] in, the users in the order they came, so that the club goes on as the one it was taken from: nobody
    // is told anything, as nothing happened.
    private fun restore(state: ClubState) {
        mainRoom.restoreHistory(state.lastMessages)
        for (saved in state.users) {
            val user = User(saved.presence, saved.fingerprint, saved.profile, outbox)
            users[saved.presence] = user
            mainRoom.add(user)
        }
    }

    // Whether someone in the club other than [asker] has [nick] as their name.
    private fun isTaken(nick: Nick, asker: User? = null): Boolean =
        users.values.any { it !== asker && it.profile.nick.isSameNameAs(nick) }

    companion object {
        /** Returns the club that [bytes] of [snapshot] hold, or null if they are damaged; no nick starts with [reservedFirst]. */
        fun restoredOrNull(bytes: ByteArray, reservedFirst: Char): LocalClub? =
            ClubSnapshotCodec.decodeOrNull(bytes, reservedFirst)?.let { state -> LocalClub().also { it.restore(state) } }
    }
}
