package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Member

/**
 * A room in the chat: who is in it, and who gets what.
 *
 * It holds the room's one rule for who gets an event: a message goes to everyone in it but its sender, a
 * join to everyone else, a departure and a change of nick to everyone. Apart from terminals and SSH, it can
 * be tested alone.
 */
internal class Room {
    private val members = mutableSetOf<Member>()

    /** Adds [member], and tells everyone else. */
    fun add(member: Member) {
        members += member
        broadcast(ChatEvent.Joined(member.profile, member.fingerprint), except = member)
    }

    /** Removes [member] and tells the others. Does nothing if they're not in the room. */
    fun remove(member: Member) {
        if (members.remove(member)) broadcast(ChatEvent.Left(member.profile, member.fingerprint))
    }

    /** Passes [text] from [member] to everyone else. */
    fun say(member: Member, text: String) {
        broadcast(ChatEvent.Said(member.profile, text), except = member)
    }

    /** Tells everyone in the room about [event]. */
    fun announce(event: ChatEvent) {
        broadcast(event)
    }

    private fun broadcast(event: ChatEvent, except: Member? = null) {
        for (member in members) if (member !== except) member.post(event)
    }
}
