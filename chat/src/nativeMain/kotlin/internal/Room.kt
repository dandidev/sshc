package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.User

/**
 * A room: who is in it and who gets what. A message goes to everyone but its sender, a join to everyone else,
 * a departure or a rename to everyone.
 */
internal class Room {
    private val members = mutableSetOf<User>()

    /** The users in the room. */
    val users: Set<User> get() = members

    /** Adds [user] and tells everyone else. */
    fun add(user: User) {
        members += user
        broadcast(ChatEvent.Joined(user.profile, user.fingerprint), except = user)
    }

    /** Removes [user] and tells the others; does nothing if [user] isn't in the room. */
    fun remove(user: User) {
        if (members.remove(user)) broadcast(ChatEvent.Left(user.profile, user.fingerprint))
    }

    /** Adds [user], if not in the room yet, without telling anyone. */
    fun addQuietly(user: User) {
        members += user
    }

    /** Removes [user] without telling anyone. */
    fun removeQuietly(user: User) {
        members -= user
    }

    /** Passes [text] from [user] to everyone else. */
    fun say(user: User, text: String) {
        broadcast(ChatEvent.Said(user.profile, text), except = user)
    }

    /** Posts [event] to everyone in the room but [sender]. */
    fun postToOthers(sender: User, event: ChatEvent) {
        broadcast(event, except = sender)
    }

    /** Posts [event] to everyone in the room. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: User? = null) {
        for (user in members) if (user !== except) user.post(event)
    }
}
