package io.github.dandidev.sshc.load.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PresenceTest {
    private val presence = Presence()

    private fun inChat(vararg names: String) = names.forEach(presence::joined)

    @Test
    fun `a line goes to everyone in the chat but the sender`() {
        inChat("alice", "bob", "carol")
        assertEquals(setOf("bob", "carol"), presence.hearersOf("alice"))
    }

    @Test
    fun `someone who is not in the chat cannot say anything`() {
        assertNull(presence.hearersOf("alice"))
    }

    @Test
    fun `someone who is in the chat already cannot join again`() {
        inChat("alice")
        assertFailsWith<IllegalArgumentException> { presence.joined("alice") }
    }

    @Test
    fun `whoever left hears nothing and says nothing`() {
        inChat("alice", "bob", "carol")
        presence.left("bob")
        assertEquals(setOf("carol"), presence.hearersOf("alice"))
        assertNull(presence.hearersOf("bob"))
    }

    @Test
    fun `a client that left can join again`() {
        inChat("alice", "bob")
        presence.left("alice")
        presence.joined("alice")
        assertEquals(setOf("alice"), presence.hearersOf("bob"))
    }
}
