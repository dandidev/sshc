package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Room

// How many of its last messages #main keeps, to show to whoever joins.
internal const val MAIN_ROOM_HISTORY_MESSAGES = 20

/**
 * The chat: its users, its room and the rules for the whole chat (who is admitted, free nicks, colors). A
 * deterministic state machine: [apply] is the only way to change it. [onEvents] runs when events start waiting
 * for a user. Reactor thread only.
 */
public class Chat(private val onEvents: (User) -> Unit) {
    private val mainRoom = Room(historyMessages = MAIN_ROOM_HISTORY_MESSAGES)
    private val users = mutableMapOf<String, User>() // by fingerprint: one user per key

    /** Returns the user with the key [fingerprint], or null if they aren't in the chat. */
    public fun userOrNull(fingerprint: String): User? = users[fingerprint]

    /**
     * Applies [command] and returns the [Admission] if it is a join, otherwise null. A command about someone not in
     * the chat, or a join that is refused, changes nothing.
     */
    public fun apply(command: ChatCommand): Admission? {
        when (command) {
            is ChatCommand.Join -> return admit(command)
            is ChatCommand.Say -> users[command.fingerprint]?.let { mainRoom.say(it, command.text) }
            is ChatCommand.ChangeNick -> users[command.fingerprint]?.let { changeNick(it, command.wantedNick) }
            is ChatCommand.ChangeColor -> users[command.fingerprint]?.let { changeColor(it, command.color) }
            is ChatCommand.LeaveChat -> users[command.fingerprint]?.let(::leave)
        }
        return null
    }

    // The one place that decides who comes in: a name that isn't a nick as it is, a key that is in the chat already, and
    // a nick that is taken are refused, in that order; anyone else is a new user, welcomed, and announced to the others.
    private fun admit(command: ChatCommand.Join): Admission {
        val nick = command.wantedNick
        if (!NickPolicy.isAllowed(nick)) return Admission.NickNotAllowed
        if (command.fingerprint in users) return Admission.AlreadyIn
        if (isTaken(nick)) return Admission.NickTaken(nick)
        val user = User(command.fingerprint, Profile(nick, command.color), onEvents)
        users[command.fingerprint] = user
        user.post(ChatEvent.Welcome(user.profile))
        mainRoom.join(user)
        return Admission.Admitted(nick)
    }

    // The same rule as at login, then the same check that the nick is free.
    private fun changeNick(user: User, wantedNick: String) {
        val old = user.profile.nick
        when {
            !NickPolicy.isAllowed(wantedNick) -> user.post(ChatEvent.NickNotAllowed(wantedNick))
            wantedNick == old -> {}
            isTaken(wantedNick, ignoring = user) -> user.post(ChatEvent.NickTaken(wantedNick))
            else -> {
                user.profile = user.profile.copy(nick = wantedNick)
                mainRoom.announce(ChatEvent.NickChanged(old, user.fingerprint, user.profile))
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
    }

    private fun isTaken(nick: String, ignoring: User? = null) =
        users.values.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }
}
