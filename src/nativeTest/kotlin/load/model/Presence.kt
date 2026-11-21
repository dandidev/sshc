package io.github.dandidev.sshc.load.model

/** The room a client is in now: the main room, or the private room with one other client. */
internal sealed interface Room {
    data object Main : Room

    /** The private room with the client named [with]. */
    data class Private(val with: String) : Room
}

/** What came of a client saying something. */
internal sealed interface Said {
    /**
     * It was said in [room]: the clients in [textTo] get the text, and those in [noticeTo] only a notice that it was
     * written to them, as they are in another room.
     */
    data class Heard(val room: Room, val textTo: Set<String>, val noticeTo: Set<String>) : Said

    /** The chat takes no such line: the sender is not in it, or the other is not, or it is the sender itself. */
    data object Refused : Said
}

/**
 * Where each client is in the chat and who gets what it says, by the chat's rules: everyone in the chat has a current
 * room; a line goes to those whose current room it is, and to those who belong to a private room but are elsewhere it
 * only brings a notice; a private message takes its sender into the room; someone who leaves the chat closes their
 * private rooms and brings back to the main room those who were in them. The limit of ten private rooms is not
 * modelled: a script must keep within it. Chat thread only.
 */
internal class Presence {
    private val current = mutableMapOf<String, Room>()
    private val privateRooms = mutableSetOf<Set<String>>() // each room as its two clients
    private val withoutConnection = mutableSetOf<String>() // in the chat still, for the grace after a lost connection

    /** How many private rooms are open. */
    val privateRoomCount: Int get() = privateRooms.size

    /** Puts [client] in the chat, in the main room. */
    fun joined(client: String) {
        require(client !in current) { "$client is in the chat already" }
        current[client] = Room.Main
    }

    /**
     * Notes that the connection of [client] was lost: it stays in the chat, with its rooms, for the server's grace, but
     * hears nothing, until [left].
     */
    fun lost(client: String) {
        if (client in current) withoutConnection += client
    }

    /**
     * Takes [client] out of the chat and closes its private rooms; returns those who were in one of them and are
     * back in the main room now.
     */
    fun left(client: String): Set<String> {
        current.remove(client)
        withoutConnection -= client
        val closed = privateRooms.filter { client in it }
        privateRooms.removeAll(closed.toSet())
        val broughtBack = mutableSetOf<String>()
        for (other in closed.map { (it - client).single() }) {
            if (current[other] == Room.Private(client)) {
                current[other] = Room.Main
                broughtBack += other
            }
        }
        return broughtBack
    }

    /** Returns the room [client] is in, or null if it is not in the chat. */
    fun roomOf(client: String): Room? = current[client]

    /** Says what [sender] says in the room it is in now. */
    fun said(sender: String): Said {
        return when (val room = current[sender] ?: return Said.Refused) {
            Room.Main -> Said.Heard(room, textTo = current.filter { it.value == Room.Main }.keys - sender - withoutConnection, noticeTo = emptySet())
            is Room.Private -> hearingInRoomWith(sender, room.with)
        }
    }

    /** Says what [sender] says as a private message to [to], which opens their room and takes [sender] into it. */
    fun saidPrivately(sender: String, to: String): Said {
        if (sender == to || sender !in current || to !in current) return Said.Refused
        privateRooms += setOf(sender, to)
        val heard = hearingInRoomWith(sender, to)
        current[sender] = Room.Private(to)
        return heard
    }

    /** Takes [client] into its private room with [with]; returns false if there is none, and then nothing changes. */
    fun wentToPrivate(client: String, with: String): Boolean {
        if (client !in current || setOf(client, with) !in privateRooms) return false
        current[client] = Room.Private(with)
        return true
    }

    /**
     * Notes that the server took [client] into a private room with [with], as its notice told, whatever this model
     * thought: the room exists, and [client] is in it.
     */
    fun enteredPrivate(client: String, with: String) {
        if (client !in current) return
        privateRooms += setOf(client, with)
        current[client] = Room.Private(with)
    }

    /** Takes [client] back to the main room; a room with someone who has left the chat is closed. */
    fun wentToMain(client: String) {
        val room = current[client] as? Room.Private ?: return
        current[client] = Room.Main
        if (room.with !in current) privateRooms -= setOf(client, room.with)
    }

    private fun hearingInRoomWith(sender: String, other: String): Said.Heard {
        val room = Room.Private(other)
        if (other in withoutConnection) return Said.Heard(room, textTo = emptySet(), noticeTo = emptySet())
        val isInIt = current[other] == Room.Private(sender)
        return Said.Heard(room, textTo = if (isInIt) setOf(other) else emptySet(), noticeTo = if (isInIt) emptySet() else setOf(other))
    }
}
