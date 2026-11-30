package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickPolicy
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.chat.Renaming

// How many of its last messages #main keeps, to show to whoever joins.
internal const val MAIN_ROOM_HISTORY_MESSAGES = 20

/**
 * The chat: its users, its room and the rules for the whole chat (who is admitted, free nicks, colors). A
 * deterministic state machine: [apply] is the only way to change it. Reactor thread only.
 */
internal open class Chat {
    private val mainRoom = Room(historyMessages = MAIN_ROOM_HISTORY_MESSAGES)
    private val users = mutableMapOf<String, User>() // by fingerprint: one user per key
    private val usersWithEvents = ArrayDeque<User>() // in the order their first waiting event came

    /** Returns how the user with the key [fingerprint] appears now, or null if they aren't in the chat. */
    open fun profileOrNull(fingerprint: String): Profile? = users[fingerprint]?.profile

    /** Takes the waiting events of every user, by their fingerprint. */
    open fun takeEvents(): Map<String, List<ChatEvent>> {
        val events = usersWithEvents.associate { it.fingerprint to it.takeEvents() }
        usersWithEvents.clear()
        return events
    }

    /** Carries out [command] and returns what became of it, as `ChatApi.apply` tells. */
    open fun apply(command: ChatCommand): CommandOutcome = when (command) {
        is ChatCommand.Join -> admit(command)
        is ChatCommand.Say -> forUserOf(command) { applied { mainRoom.say(it, command.text) } }
        is ChatCommand.ChangeNick -> forUserOf(command) { changeNick(it, command.wantedNick) }
        is ChatCommand.ChangeColor -> forUserOf(command) { applied { changeColor(it, command.color) } }
        is ChatCommand.LeaveChat -> forUserOf(command) { applied { leave(it) } }
    }

    private inline fun forUserOf(command: ChatCommand, act: (User) -> CommandOutcome): CommandOutcome =
        users[command.fingerprint]?.let(act) ?: CommandOutcome.NotInChat

    private inline fun applied(change: () -> Unit): CommandOutcome {
        change()
        return CommandOutcome.Applied
    }

    // The one place that decides who comes in: a name that isn't a nick as it is, a key that is in the chat already, and
    // a nick that is taken are refused, in that order; anyone else is a new user, welcomed, and announced to the others.
    private fun admit(command: ChatCommand.Join): Admission {
        val nick = command.wantedNick
        val problem = nickProblemOrNull(nick)
        if (problem == NickProblem.NOT_ALLOWED) return Admission.NickNotAllowed
        if (command.fingerprint in users) return Admission.AlreadyIn
        if (problem == NickProblem.TAKEN) return Admission.NickTaken(nick)
        val user = User(command.fingerprint, Profile(nick, command.color), onEvents = usersWithEvents::add)
        users[command.fingerprint] = user
        user.post(ChatEvent.Welcome(user.profile))
        mainRoom.join(user)
        return Admission.Admitted(nick)
    }

    // Checked as at a join; the person's own nick passes the check, and asking for it changes nothing.
    private fun changeNick(user: User, wantedNick: String): Renaming {
        val old = user.profile.nick
        return when (nickProblemOrNull(wantedNick, asker = user)) {
            NickProblem.NOT_ALLOWED -> {
                user.post(ChatEvent.NickNotAllowed(wantedNick))
                Renaming.NickNotAllowed(old)
            }
            NickProblem.TAKEN -> {
                user.post(ChatEvent.NickTaken(wantedNick))
                Renaming.NickTaken(old)
            }
            null -> if (wantedNick == old) {
                user.post(ChatEvent.NickUnchanged(old))
                Renaming.Unchanged(old)
            } else {
                user.profile = user.profile.copy(nick = wantedNick)
                mainRoom.announce(ChatEvent.NickChanged(old, user.fingerprint, user.profile))
                Renaming.Renamed(old, wantedNick)
            }
        }
    }

    private fun changeColor(user: User, color: NickColor) {
        user.profile = user.profile.copy(color = color)
        user.post(ChatEvent.ColorChanged(color))
    }

    private fun leave(user: User) {
        users.remove(user.fingerprint)
        mainRoom.leave(user)
        usersWithEvents.remove(user) // someone gone is shown nothing more
    }

    // The one check of a wanted nick, at a join and at a wish for another one: [asker] is the person in the chat who
    // asks, whose own nick is no one else's.
    private fun nickProblemOrNull(nick: String, asker: User? = null): NickProblem? = when {
        !NickPolicy.isAllowed(nick) -> NickProblem.NOT_ALLOWED
        users.values.any { it !== asker && it.profile.nick.equals(nick, ignoreCase = true) } -> NickProblem.TAKEN
        else -> null
    }

    // Why a wanted nick can't be had.
    private enum class NickProblem { NOT_ALLOWED, TAKEN }
}
