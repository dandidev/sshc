package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Room

private const val RANDOM_COLOR = "random"

/** What became of someone who asked to join the chat. */
public sealed interface JoinResult {
    /** A person let in as [user]. */
    public data class Joined(val user: User) : JoinResult

    /** A person kept out, as their name holds what a terminal could act on. */
    public data object NameRefused : JoinResult
}

/**
 * The chat: its users, its room and the rules for the whole chat (allowed names, free nicks, colors).
 * [onEvents] runs when events start waiting for a user; [pickColor] colors each newcomer. Reactor thread only.
 */
public class Chat(
    private val onEvents: (User) -> Unit,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val room = Room()
    private val users = mutableMapOf<String, User>() // by fingerprint: one user per key

    /**
     * Lets a person in: a known [fingerprint] gets its user back and only that user is welcomed, anyone else joins
     * as a new user with a unique nick.
     */
    public fun join(fingerprint: String, username: String): JoinResult {
        if (!NickPolicy.isValidName(username)) return JoinResult.NameRefused
        val known = users[fingerprint]
        if (known != null) {
            known.post(ChatEvent.Welcome(known.profile))
            return JoinResult.Joined(known)
        }
        val nick = NickPolicy.uniqueNick(NickPolicy.cleanNick(username, fingerprint), ::isTaken)
        val user = User(fingerprint, Profile(nick, pickColor()), onEvents)
        users[fingerprint] = user
        user.post(ChatEvent.Welcome(user.profile))
        room.add(user)
        return JoinResult.Joined(user)
    }

    /** Passes [text] from [user] to everyone else in the room. */
    public fun say(user: User, text: String) {
        room.say(user, text)
    }

    /** Renames [user] to a cleaned-up [wanted], unless someone else in the chat has that name. */
    public fun changeNick(user: User, wanted: String) {
        val old = user.profile.nick
        val clean = NickPolicy.cleanNick(wanted, user.fingerprint)
        when {
            clean == old -> {}
            isTaken(clean, ignoring = user) -> user.post(ChatEvent.NickTaken(clean))
            else -> {
                user.profile = user.profile.copy(nick = clean)
                room.announce(ChatEvent.Renamed(old, user.fingerprint, user.profile))
            }
        }
    }

    /** Sets the color of [user] to the one called [name], or to a random one if [name] says so. */
    public fun changeColor(user: User, name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) NickColor.entries.random() else NickColor.namedOrNull(name)
        if (color == null) {
            user.post(ChatEvent.UnknownColor(NickColor.entries.map { it.label }))
        } else {
            user.profile = user.profile.copy(color = color)
            user.post(ChatEvent.ColorSet(name))
        }
    }

    /** Removes [user] from the chat and tells the room; a second call does nothing. */
    public fun leave(user: User) {
        if (users[user.fingerprint] !== user) return
        users.remove(user.fingerprint)
        room.remove(user)
    }

    private fun isTaken(nick: String) = isTaken(nick, ignoring = null)

    private fun isTaken(nick: String, ignoring: User?) =
        users.values.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }
}
