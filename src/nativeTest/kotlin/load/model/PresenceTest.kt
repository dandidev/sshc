package io.github.dandidev.sshc.load.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresenceTest {
    private val presence = Presence()

    private fun inChat(vararg names: String) = names.forEach(presence::joined)

    private fun heard(room: Room, textTo: Set<String> = emptySet(), noticeTo: Set<String> = emptySet()) = Said.Heard(room, textTo, noticeTo)

    @Test
    fun `whoever joins is in the main room`() {
        inChat("alice")
        assertEquals(Room.Main, presence.roomOf("alice"))
        assertNull(presence.roomOf("bob"), "not in the chat")
        assertFailsWith<IllegalArgumentException> { presence.joined("alice") }
    }

    @Test
    fun `a message in the main room goes to everyone in it but the sender`() {
        inChat("alice", "bob", "carol")
        assertEquals(heard(Room.Main, textTo = setOf("bob", "carol")), presence.said("alice"))
    }

    @Test
    fun `someone who is not in the chat cannot say anything`() {
        assertEquals(Said.Refused, presence.said("alice"))
    }

    @Test
    fun `a private message gives the one in the main room a notice and takes the sender into the room`() {
        inChat("alice", "bob", "carol")
        assertEquals(heard(Room.Private("bob"), noticeTo = setOf("bob")), presence.saidPrivately("alice", "bob"))
        assertEquals(Room.Private("bob"), presence.roomOf("alice"))
        assertEquals(Room.Main, presence.roomOf("bob"), "the one written to stays where it is")
    }

    @Test
    fun `someone who went into a private room does not hear the main room`() {
        inChat("alice", "bob", "carol")
        presence.saidPrivately("alice", "bob")
        assertEquals(heard(Room.Main, textTo = setOf("bob")), presence.said("carol"))
    }

    @Test
    fun `a line in a private room is text for the one who is in it and a notice for the one who is elsewhere`() {
        inChat("alice", "bob")
        presence.saidPrivately("alice", "bob")
        assertEquals(heard(Room.Private("bob"), noticeTo = setOf("bob")), presence.said("alice"), "bob is in the main room")
        presence.saidPrivately("bob", "alice")
        assertEquals(heard(Room.Private("bob"), textTo = setOf("bob")), presence.said("alice"), "bob went in")
        assertEquals(heard(Room.Private("alice"), textTo = setOf("alice")), presence.said("bob"))
    }

    @Test
    fun `going back to the main room leaves the private room open for the next notice`() {
        inChat("alice", "bob")
        presence.saidPrivately("alice", "bob")
        presence.wentToMain("alice")
        assertEquals(Room.Main, presence.roomOf("alice"))
        assertEquals(heard(Room.Private("alice"), noticeTo = setOf("alice")), presence.saidPrivately("bob", "alice"))
    }

    @Test
    fun `the private rooms that are open are counted and closing one takes it off`() {
        inChat("alice", "bob", "carol")
        assertEquals(0, presence.privateRoomCount)
        presence.saidPrivately("alice", "bob")
        presence.saidPrivately("bob", "alice")
        presence.saidPrivately("carol", "alice")
        assertEquals(2, presence.privateRoomCount)
        presence.left("alice")
        assertEquals(0, presence.privateRoomCount)
    }

    @Test
    fun `a client whose connection was lost stays in the chat and its rooms stay but it hears nothing`() {
        inChat("alice", "bob", "carol")
        presence.saidPrivately("alice", "bob")
        presence.saidPrivately("bob", "alice")
        presence.lost("alice")
        assertEquals(Room.Private("alice"), presence.roomOf("bob"), "bob is not brought back yet")
        assertEquals(heard(Room.Main), presence.said("carol"), "nobody is in the main room with carol")
        assertEquals(heard(Room.Private("alice")), presence.said("bob"), "nobody to hear it, nobody to tell")
        assertEquals(heard(Room.Private("alice")), presence.saidPrivately("bob", "alice"))
    }

    @Test
    fun `when the grace is over the lost client leaves and the one in its room is brought back`() {
        inChat("alice", "bob")
        presence.saidPrivately("alice", "bob")
        presence.saidPrivately("bob", "alice")
        presence.lost("alice")
        assertEquals(setOf("bob"), presence.left("alice"))
        assertEquals(Room.Main, presence.roomOf("bob"))
        presence.joined("alice")
        assertEquals(Room.Main, presence.roomOf("alice"))
    }

    @Test
    fun `a client that is lost does not hear the main room`() {
        inChat("alice", "bob", "carol")
        presence.lost("bob")
        assertEquals(heard(Room.Main, textTo = setOf("carol")), presence.said("alice"))
    }

    @Test
    fun `a room the server put a client in is there whatever the model thought and closes when the client is back with its other gone`() {
        inChat("alice")
        presence.enteredPrivate("alice", "bob")
        assertEquals(Room.Private("bob"), presence.roomOf("alice"))
        assertEquals(1, presence.privateRoomCount)
        presence.wentToMain("alice")
        assertEquals(Room.Main, presence.roomOf("alice"))
        assertEquals(0, presence.privateRoomCount, "bob is not in the chat, so the room is gone")
    }

    @Test
    fun `a client can go to a private room only if there is one`() {
        inChat("alice", "bob")
        assertFalse(presence.wentToPrivate("alice", "bob"), "no conversation yet")
        presence.saidPrivately("bob", "alice")
        assertTrue(presence.wentToPrivate("alice", "bob"))
        assertEquals(Room.Private("bob"), presence.roomOf("alice"))
    }

    @Test
    fun `a private message to oneself or to someone who is not there is refused and changes nothing`() {
        inChat("alice")
        assertEquals(Said.Refused, presence.saidPrivately("alice", "alice"))
        assertEquals(Said.Refused, presence.saidPrivately("alice", "bob"))
        assertEquals(Said.Refused, presence.saidPrivately("bob", "alice"))
        assertEquals(Room.Main, presence.roomOf("alice"))
    }

    @Test
    fun `when someone leaves the chat their private rooms close and those who were in them are back in the main room`() {
        inChat("alice", "bob", "carol")
        presence.saidPrivately("alice", "bob")
        presence.saidPrivately("bob", "alice")
        presence.saidPrivately("carol", "alice")
        assertEquals(setOf("bob", "carol"), presence.left("alice"))
        assertEquals(Room.Main, presence.roomOf("bob"))
        assertEquals(Room.Main, presence.roomOf("carol"))
        assertNull(presence.roomOf("alice"))
    }

    @Test
    fun `someone whose room closed while they were in the main room is not reported`() {
        inChat("alice", "bob")
        presence.saidPrivately("alice", "bob")
        presence.wentToMain("alice")
        assertEquals(emptySet(), presence.left("bob"))
    }

    @Test
    fun `a client that left can join again with no rooms`() {
        inChat("alice", "bob")
        presence.saidPrivately("alice", "bob")
        presence.left("alice")
        presence.joined("alice")
        assertEquals(Room.Main, presence.roomOf("alice"))
        assertFalse(presence.wentToPrivate("alice", "bob"), "the room closed with her leaving")
    }
}
