package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.User

/**
 * The room: who is in it, who gets what, and its last [historyMessages] messages, which it shows to whoever joins.
 * What happens in the room goes to its users: a message to everyone but its sender, a join to everyone else, a
 * departure or a rename to everyone.
 */
internal class Room(private val historyMessages: Int) {
    private val users = mutableSetOf<User>()
    private val lastMessages = ArrayDeque<ChatEvent.Said>()

    /** The room's last messages, oldest first, as their senders appeared then. */
    val history: List<ChatEvent.Said> get() = lastMessages.toList()

    /** Adds [user], tells everyone else, and shows [user] the room's last messages, as they were said. */
    fun join(user: User) {
        users += user
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
        for (said in lastMessages) user.post(said)
    }

    /** Removes [user] and tells those in the room; does nothing if [user] isn't in the room. */
    fun leave(user: User) {
        if (users.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Passes [text] from [user] to everyone else, and remembers it. */
    fun say(user: User, text: String) {
        val said = ChatEvent.Said(user.profile, text)
        lastMessages.addLast(said)
        if (lastMessages.size > historyMessages) lastMessages.removeFirst()
        broadcast(said, except = user)
    }

    /** Posts [event] to everyone in the room. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in users) if (user !== except) user.post(event)
    }
}
