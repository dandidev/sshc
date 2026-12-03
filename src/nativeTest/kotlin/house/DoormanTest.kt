package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.FakeSshServer
import io.github.dandidev.sshc.NICK_NOT_ALLOWED_NOTICE
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.takeLogged
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one outside the house: a name that is no nick is turned away, anyone else is let past as a guest. */
class DoormanTest {
    private val ssh = FakeSshServer()
    private val doorman = Doorman(ssh)

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    @Test
    fun `a client whose name is a nick is let past as a guest with all the reception needs and nothing is said yet`() {
        val client = ssh.client("alice")
        val guest = assertNotNull(doorman.admitOrNull(client.connectedClient))
        assertEquals(client.id, guest.id)
        assertEquals(client.id.presence(), guest.presence)
        assertEquals(fingerprint("alice"), guest.fingerprint)
        assertEquals("alice", guest.username.toString())
        assertEquals(nick("alice"), guest.nick)
        assertEquals("", client.takeSentText())
        assertEquals(false, client.isClosed)
        assertEquals(emptyList(), takeLogged())
    }

    @Test
    fun `a name that is no nick is turned away and told why and closed with exit status 1 and logged`() {
        val hostile = ssh.client("ali\u0007ce", clientAddress = "203.0.113.9:50001")
        assertNull(doorman.admitOrNull(hostile.connectedClient))
        // The notice is wider than the terminal, so it is wrapped where it had a space.
        assertTrue(NICK_NOT_ALLOWED_NOTICE in hostile.takeSentText().replace("\r\n", " "))
        assertEquals(1, hostile.closeStatus)
        assertEquals(
            listOf("INFO 203.0.113.9:50001 SHA256:alice - join refused, username 'ali\\x07ce': nick not allowed"),
            takeLogged(),
        )
    }
}
