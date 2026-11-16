package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.RoomId
import io.github.dandidev.sshc.chat.User

/** How many of its last messages a room keeps, to show to whoever goes there. */
internal const val ROOM_HISTORY_MESSAGES = 20

/**
 * The room [id]: who is in it, who gets what, and its last messages. What happens in the room goes only to its
 * members who are in it now, the room being their current one: a message to everyone but its sender, a join to
 * everyone else, a departure or a rename to everyone.
 */
internal class Room(val id: RoomId) {
    private val members = mutableSetOf<User>()
    private val remembered = ArrayDeque<ChatEvent.Said>()

    /** The room's last messages, oldest first, as their senders appeared then. */
    val history: List<ChatEvent.Said> get() = remembered.toList()

    /** The users who belong to the room, wherever they are now. */
    val users: Set<User> get() = members

    /** Adds [user] and tells everyone else. */
    fun add(user: User) {
        members += user
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Removes [user] and tells those in the room; does nothing if [user] isn't a member. */
    fun remove(user: User) {
        if (members.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Adds [user], if not in the room yet, without telling anyone. */
    fun addQuietly(user: User) {
        members += user
    }

    /** Removes [user] without telling anyone; does nothing if [user] isn't a member. */
    fun removeQuietly(user: User) {
        members -= user
    }

    /** Passes [text] from [user] to everyone else, and remembers it. */
    fun say(user: User, text: String) {
        val said = ChatEvent.Said(user.profile, text)
        remember(said)
        broadcast(said, except = user)
    }

    /** Keeps [said] as one of the room's last messages, dropping the oldest when there are too many. */
    fun remember(said: ChatEvent.Said) {
        remembered.addLast(said)
        if (remembered.size > ROOM_HISTORY_MESSAGES) remembered.removeFirst()
    }

    /** Posts [event] to everyone in the room now. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in members) if (user !== except && user.currentRoom.id == id) user.post(event)
    }
}
