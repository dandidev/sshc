package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.User

/** Who is in a room and who gets what: a message everyone but its sender, a join everyone else, a departure or rename everyone. */
internal class Room {
    private val users = mutableSetOf<User>()

    /** Everyone else is told. */
    fun add(user: User) {
        users += user
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Everyone is told; does nothing if [user] isn't in the room. */
    fun remove(user: User) {
        if (users.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Everyone but [user] gets it. */
    fun say(user: User, text: String) {
        broadcast(ChatEvent.Said(user.profile, text), except = user)
    }

    /** Everyone in the room gets [event]. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in users) if (user !== except) user.post(event)
    }
}
