package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.User

/** How many of its last messages a room keeps, to show to whoever joins. */
internal const val ROOM_HISTORY_MESSAGES = 20

/**
 * The room: who is in it, who gets what, and its last messages. What happens in the room goes to its members: a
 * message to everyone but its sender, a join to everyone else, a departure or a rename to everyone.
 */
internal class Room {
    private val members = mutableSetOf<User>()
    private val remembered = ArrayDeque<ChatEvent.Said>()

    /** The room's last messages, oldest first, as their senders appeared then. */
    val history: List<ChatEvent.Said> get() = remembered.toList()

    /** Adds [user] and tells everyone else. */
    fun add(user: User) {
        members += user
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Removes [user] and tells those in the room; does nothing if [user] isn't a member. */
    fun remove(user: User) {
        if (members.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Passes [text] from [user] to everyone else, and remembers it. */
    fun say(user: User, text: String) {
        val said = ChatEvent.Said(user.profile, text)
        remembered.addLast(said)
        if (remembered.size > ROOM_HISTORY_MESSAGES) remembered.removeFirst()
        broadcast(said, except = user)
    }

    /** Posts [event] to everyone in the room. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in members) if (user !== except) user.post(event)
    }
}
