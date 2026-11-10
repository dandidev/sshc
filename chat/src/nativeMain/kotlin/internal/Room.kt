package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.User
import io.github.dandidev.sshc.chat.cleanNick
import io.github.dandidev.sshc.chat.findUniqueNick

private const val RANDOM_COLOR = "random"

/**
 * The chat room: who is in it, and which events each user gets.
 *
 * It holds the room's rules, such as unique nicks, apart from terminals and SSH, so it can be tested alone.
 */
internal class Room {
    private val users = mutableSetOf<User>()

    /** Adds [user], with a suffix on their nick if it's taken, and tells everyone. */
    fun join(user: User) {
        val nick = findUniqueNick(user.profile.nick, ::isTaken)
        user.profile = user.profile.copy(nick = nick)
        users += user
        user.post(ChatEvent.Welcome(user.profile))
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Removes [user] and tells the others. Does nothing if they're not in the room. */
    fun leave(user: User) {
        if (users.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Passes [text] from [user] to everyone else. */
    fun say(user: User, text: String) {
        broadcast(ChatEvent.Said(user.profile, text), except = user)
    }

    /** Renames [user] to a cleaned-up [wanted], unless someone else has that name. */
    fun changeNick(user: User, wanted: String) {
        val old = user.profile.nick
        val clean = cleanNick(wanted, user.fingerprint)
        when {
            clean == old -> {} // no change
            isTaken(clean, ignoring = user) -> user.post(ChatEvent.NickTaken(clean))
            else -> {
                user.profile = user.profile.copy(nick = clean)
                broadcast(ChatEvent.Renamed(old, user.fingerprint, user.profile))
            }
        }
    }

    /** Sets the color of [user] to the one called [name], or to a random one if [name] says so. */
    fun changeColor(user: User, name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) NickColor.entries.random() else NickColor.namedOrNull(name)
        if (color == null) {
            user.post(ChatEvent.UnknownColor(NickColor.entries.map { it.label }))
        } else {
            user.profile = user.profile.copy(color = color)
            user.post(ChatEvent.ColorSet(name))
        }
    }

    private fun isTaken(nick: String) = isTaken(nick, ignoring = null)

    private fun isTaken(nick: String, ignoring: User?) =
        users.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in users) if (user !== except) user.post(event)
    }
}
