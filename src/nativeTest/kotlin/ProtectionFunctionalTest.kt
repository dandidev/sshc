package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val CONNECTIONS_PER_IP_LIMIT = 16
private const val BUSY_ROOM_SENDERS = 12

/** How the server stands up to clients that misbehave. */
class ProtectionFunctionalTest {
    @Test
    fun `silent connections do not block logins`() = withServer { server ->
        repeat(3) { server.openSilentConnection("127.0.3.1") }
        server.connect("late", source = "127.0.3.2").await("Welcome")
    }

    @Test
    fun `connections per IP are capped without affecting others`() = withServer { server ->
        repeat(CONNECTIONS_PER_IP_LIMIT + 1) { server.openSilentConnection("127.0.3.3") }
        server.awaitLog("Reject;127.0.3.3")
        server.connect("other", source = "127.0.3.4").await("Welcome")
    }

    @Test
    fun `control characters in a username reach nobody`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        server.connect("\u001b[2J\u0007evil\r\n* fake")
        val seen = bob.await("joined")
        assertTrue("evil" in seen, seen)
        assertFalse("\u001b[2J" in seen || "\u0007" in seen, seen)
        val log = server.awaitLog("Connect;")
        assertFalse("\u001b[2J" in log, log)
    }

    @Test
    fun `semicolons in a nick cannot add log fields`() = withServer { server ->
        server.connect("a;b;c")
        server.awaitLog("Connect;a_b_c;SHA256:")
    }

    @Test
    fun `a client that never reads does not hold up the others`() = withServer { server ->
        server.connect("frozen", source = "127.0.3.5") // never reads anything
        val alice = server.connect("alice", source = "127.0.3.6")
        val bob = server.connect("bob", source = "127.0.3.7")
        alice.await("Welcome")
        bob.await("Welcome")
        alice.send((1..MESSAGE_BURST).joinToString("") { "${"x".repeat(900)}-$it-\r" })
        bob.await("-$MESSAGE_BURST-")
    }

    @Test
    fun `a busy room loses no messages`() = withServer { server ->
        val reader = server.connect("reader")
        reader.await("Welcome")
        val senders = (1..BUSY_ROOM_SENDERS).map { server.connect("s$it", source = "127.0.4.$it") }
        senders.forEach { it.await("Welcome") }
        val wanted = senders.flatMapIndexed { s, sender ->
            val lines = (1..MESSAGE_BURST).map { "<$s.$it>" }
            sender.send(lines.joinToString("") { "$it\r" })
            lines
        }
        reader.awaitAll(wanted)
        assertEquals(BUSY_ROOM_SENDERS * MESSAGE_BURST, wanted.toSet().size)
    }
}
