package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.User

/**
 * A room in the chat: who is in it, and who gets what.
 *
 * It holds the room's one rule for who gets an event: a message goes to everyone in it but its sender, a
 * join to everyone else, a departure and a change of nick to everyone. Apart from terminals and SSH, it can
 * be tested alone.
 */
internal class Room {
    private val users = mutableSetOf<User>()

    /** Adds [user], and tells everyone else. */
    fun add(user: User) {
        users += user
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Removes [user] and tells the others. Does nothing if they're not in the room. */
    fun remove(user: User) {
        if (users.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Passes [text] from [user] to everyone else. */
    fun say(user: User, text: String) {
        broadcast(ChatEvent.Said(user.profile, text), except = user)
    }

    /** Tells everyone in the room about [event]. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in users) if (user !== except) user.post(event)
    }
}
