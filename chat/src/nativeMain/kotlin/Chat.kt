package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Room

private const val RANDOM_COLOR = "random"

/**
 * The chat: its users, its room and the rules for the whole chat (allowed names, free nicks, colors). A
 * deterministic state machine: [apply] is the only way to change it. [onEvents] runs when events start waiting
 * for a user. Reactor thread only.
 */
public class Chat(private val onEvents: (User) -> Unit) {
    private val mainRoom = Room()
    private val users = mutableMapOf<String, User>() // by fingerprint: one user per key

    /** Returns the user with the key [fingerprint], or null if they aren't in the chat. */
    public fun userOrNull(fingerprint: String): User? = users[fingerprint]

    /** Applies [command]; a command about someone not in the chat, or a join with a refused name, changes nothing. */
    public fun apply(command: ChatCommand) {
        when (command) {
            is ChatCommand.Join -> join(command)
            is ChatCommand.Say -> users[command.fingerprint]?.let { mainRoom.say(it, command.text) }
            is ChatCommand.ChangeNick -> users[command.fingerprint]?.let { changeNick(it, command.wanted) }
            is ChatCommand.ChangeColor -> users[command.fingerprint]?.let { changeColor(it, command.name, command.randomColor) }
            is ChatCommand.LeaveChat -> users[command.fingerprint]?.takeIf { it.joinId == command.joinId }?.let(::leave)
        }
    }

    // A known key gets its user back, and only that user is welcomed; anyone else joins as a new user with a
    // unique nick.
    private fun join(command: ChatCommand.Join) {
        if (!NickPolicy.isValidName(command.username)) return
        val known = users[command.fingerprint]
        if (known != null) {
            known.joinId = command.joinId
            known.post(ChatEvent.Welcome(known.profile))
            return
        }
        val nick = NickPolicy.uniqueNick(NickPolicy.cleanNick(command.username, command.fingerprint), ::isTaken)
        val user = User(command.fingerprint, Profile(nick, command.color), command.joinId, onEvents)
        users[command.fingerprint] = user
        user.post(ChatEvent.Welcome(user.profile))
        mainRoom.add(user)
    }

    private fun changeNick(user: User, wanted: String) {
        val old = user.profile.nick
        val clean = NickPolicy.cleanNick(wanted, user.fingerprint)
        when {
            clean == old -> {}
            isTaken(clean, ignoring = user) -> user.post(ChatEvent.NickTaken(clean))
            else -> {
                user.profile = user.profile.copy(nick = clean)
                mainRoom.announce(ChatEvent.Renamed(old, user.fingerprint, user.profile))
            }
        }
    }

    private fun changeColor(user: User, name: String, randomColor: NickColor) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) randomColor else NickColor.namedOrNull(name)
        if (color == null) {
            user.post(ChatEvent.UnknownColor(NickColor.entries.map { it.label }))
        } else {
            user.profile = user.profile.copy(color = color)
            user.post(ChatEvent.ColorSet(name))
        }
    }

    private fun leave(user: User) {
        users.remove(user.fingerprint)
        mainRoom.remove(user)
    }

    private fun isTaken(nick: String) = isTaken(nick, ignoring = null)

    private fun isTaken(nick: String, ignoring: User?) =
        users.values.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }
}
