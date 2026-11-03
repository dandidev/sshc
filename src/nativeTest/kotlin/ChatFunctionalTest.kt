package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What users see of each other through real SSH connections. */
class ChatFunctionalTest {
    private fun twoUsers(test: (TestServer, TestClient, TestClient) -> Unit) = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val alice = server.connect("alice")
        alice.await("Welcome")
        bob.await("joined")
        test(server, alice, bob)
    }

    @Test
    fun `join is announced with the fingerprint`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        server.connect("alice")
        val announcement = bob.await("joined")
        assertTrue(Regex("""alice\S* \(\S{8}\) joined""").containsMatchIn(announcement), announcement)
    }

    @Test
    fun `message arrives intact`() = twoUsers { _, alice, bob ->
        alice.send("szia árvíztűrő 中 😀\r")
        assertTrue("szia árvíztűrő 中 😀" in bob.await("😀"))
    }

    @Test
    fun `character split across writes arrives whole`() = twoUsers { _, alice, bob ->
        val bytes = "á\r".encodeToByteArray()
        alice.sendBytes(bytes.copyOfRange(0, 1))
        alice.sendBytes(bytes.copyOfRange(1, bytes.size))
        bob.await("á")
    }

    @Test
    fun `arrow keys leave no trace`() = twoUsers { _, alice, bob ->
        alice.send("\u001b[Aarrow\r")
        assertFalse("[A" in bob.await("arrow"))
    }

    @Test
    fun `commands stay private`() = twoUsers { _, alice, bob ->
        alice.send("/foo secret\r/nick\r/color\r/help\r")
        alice.await("unknown command /foo")
        alice.await("usage: /nick")
        alice.await("usage: /color")
        alice.send("marker\r")
        assertFalse("secret" in bob.await("marker"))
    }

    @Test
    fun `double slash sends a literal slash`() = twoUsers { _, alice, bob ->
        alice.send("//etc/passwd\r")
        bob.await(": /etc/passwd")
    }

    @Test
    fun `a taken nick is refused`() = twoUsers { _, alice, _ ->
        alice.send("/nick BOB\r")
        alice.await("name 'BOB' is taken")
    }

    @Test
    fun `a taken nick gets a suffix on join`() = twoUsers { server, _, bob ->
        val second = server.connect("BOB", source = "127.0.0.3")
        second.await("BOB-2")
        bob.await("BOB-2")
    }

    @Test
    fun `rename and color work`() = twoUsers { _, alice, bob ->
        alice.send("/nick carol\r")
        bob.await("is now")
        alice.send("/color red\r")
        alice.await("color set to red")
        alice.send("hi\r")
        assertTrue("carol" in bob.await("hi"))
    }

    @Test
    fun `message flood is limited and the sender is told`() = twoUsers { server, alice, bob ->
        val carol = server.connect("carol", source = "127.0.0.3")
        carol.await("Welcome")
        bob.await("joined")
        alice.send((1..20).joinToString("") { "flood$it\r" })
        alice.await("too many messages")
        carol.send("marker\r")
        assertEquals(MESSAGE_BURST, Regex("flood").findAll(bob.await("marker")).count())
    }
}
