package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.MAX_UNSENT_BYTES
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val BUSY_ROOM_SENDERS = 12
private const val RESET_SOURCES = 16
private const val RESETS_PER_SOURCE = 10

private const val REFUSED_PASSWORD = "never-valid-password"

// A /help reply is outside the message limit and much longer than the request, so one client can
// fill its own SSH window by not reading. A libssh client takes in exactly its initial window, 2 MiB
// (64 packets of 32 KiB): with replies of 557 bytes the server threw the client out at 4236 requests,
// where 4236 * 557 = 2 MiB + MAX_UNSENT_BYTES, to within one reply.
private const val CLIENT_WINDOW_BYTES = 2 * 1024 * 1024

// The prompt that follows the replies comes once for each packet of requests, not for each reply, so the
// replies alone make up the output.
private val HELP_REPLY_BYTES = HELP_TEXT.encodeToByteArray().size

// More replies than the window holds: by half of what the server keeps for a client, which it keeps, or by
// more than it keeps, which it doesn't. Counted from the bytes, so that a longer /help doesn't turn the first
// into the second.
private val HELP_REQUESTS_OVER_WINDOW = (CLIENT_WINDOW_BYTES + MAX_UNSENT_BYTES / 2) / HELP_REPLY_BYTES

// The server drops a client when more than MAX_UNSENT_BYTES waits beyond what the window took (measured: after
// the window and 256 KiB). So the test sends that limit and the same again as a margin, which keeps a small change
// in the size of a reply or in what the window takes from turning the drop into a wait. No more than that: each
// reply is work for the server, and a loaded machine waits for all of it.
private const val UNSENT_LIMITS_PAST_THE_WINDOW = 2
private val HELP_REQUESTS_PAST_THE_LIMIT = (CLIENT_WINDOW_BYTES + UNSENT_LIMITS_PAST_THE_WINDOW * MAX_UNSENT_BYTES) / HELP_REPLY_BYTES

// A client that reads each round before asking for the next is sent more than twice the window and the
// queue in all: it keeps taking the output in, so the server never has to keep much for it.
private val HELP_REQUESTS_PER_ROUND = (MAX_UNSENT_BYTES / 2) / HELP_REPLY_BYTES
private const val HELP_ROUNDS_WHILE_READING = 40
private const val HELP_LAST_LINE = "send text starting with a slash"
private val LARGE_OUTPUT_TIMEOUT = 30.seconds

// Keeping each request would grow the server by about 68 MB. Not keeping them still moves it by about 8 MB.
private const val FLOODED_CHANNEL_OPENS = 200_000
private const val MAX_FLOOD_GROWTH_KIB = 30 * 1024L
private val FLOOD_TIMEOUT = 60.seconds

/** How the server stands up to clients that misbehave. */
class ProtectionFunctionalTest {
    @Test
    fun `a flood of channel requests after login does not grow the memory of the server`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val alice = server.connect("alice")
        alice.await("Welcome")
        bob.await("alice")
        val before = server.residentMemoryKib

        alice.floodWithChannelOpens(FLOODED_CHANNEL_OPENS)
        // This line comes after the flood on the same connection, so seeing it shows the server read it all.
        alice.send("after the flood\n")
        bob.await("after the flood", FLOOD_TIMEOUT)

        val growth = server.residentMemoryKib - before
        assertTrue(growth < MAX_FLOOD_GROWTH_KIB, "the server grew by $growth KiB")
    }

    @Test
    fun `silent connections do not block logins`() = withServer { server ->
        repeat(3) { server.openSilentConnection("127.0.3.1") }
        server.connect("late", source = "127.0.3.2").await("Welcome")
    }

    @Test
    fun `a storm of reset connections disturbs nobody else`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val midKeyExchange = server.openSilentConnection("127.0.6.199")
        server.awaitBanner(midKeyExchange)
        val midLogin = server.connectWithoutLogin("alice", source = "127.0.6.200")
        val resets = (1..RESET_SOURCES).flatMap { source ->
            List(RESETS_PER_SOURCE) { server.openSilentConnection("127.0.6.$source") }
        }
        resets.forEach(server::awaitBanner)
        resets.forEach(server::resetConnection)
        midLogin.login()
        midLogin.await("Welcome")
        midLogin.send("still here\r")
        bob.await("still here")
        server.loginOver(midKeyExchange).await("Welcome")
    }

    @Test
    fun `output beyond the window waits and arrives complete`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val client = server.connect("reader", source = "127.0.6.202")
        // The message comes after the requests, so seeing it means they've all been handled.
        client.send("/help\r".repeat(HELP_REQUESTS_OVER_WINDOW) + "all handled\r")
        bob.await("all handled", LARGE_OUTPUT_TIMEOUT)
        client.awaitCount(HELP_LAST_LINE, HELP_REQUESTS_OVER_WINDOW, LARGE_OUTPUT_TIMEOUT)
    }

    @Test
    fun `a client that keeps reading stays however much is sent to it`() = withServer { server ->
        val client = server.connect("reader", source = "127.0.6.203")
        client.await("Welcome")
        repeat(HELP_ROUNDS_WHILE_READING) {
            client.send("/help\r".repeat(HELP_REQUESTS_PER_ROUND))
            client.awaitCount(HELP_LAST_LINE, HELP_REQUESTS_PER_ROUND, LARGE_OUTPUT_TIMEOUT)
        }
    }

    @Test
    fun `a client that lets too much output pile up is thrown out`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val client = server.connect("notreading", source = "127.0.6.201")
        client.send("/help\r".repeat(HELP_REQUESTS_PAST_THE_LIMIT))
        server.awaitLog("Drop;NOT_READING;127.0.6.201", LARGE_OUTPUT_TIMEOUT)
        bob.await("left", LARGE_OUTPUT_TIMEOUT)
    }

    @Test
    fun `connections over the given limit are dropped and those within it stay`() = withServer(maxConnections = 2) { server ->
        val first = server.openSilentConnection("127.0.3.5")
        val second = server.openSilentConnection("127.0.3.6")
        server.openSilentConnection("127.0.3.7") // each from its own IP, so that only this limit can apply
        server.awaitLog("Drop;TOO_MANY_CONNECTIONS;127.0.3.7")
        server.loginOver(first).await("Welcome")
        server.loginOver(second).await("Welcome")
    }

    @Test
    fun `a name with control characters is thrown out and reaches nobody`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val hostile = server.connect("\u001b[2J\u0007evil\r\n* fake", source = "127.0.3.8")
        hostile.await("this name is not allowed")
        val log = server.awaitLog("Drop;INVALID_NAME;127.0.3.8")
        assertFalse("\u001b[2J" in log, log)
        val carol = server.connect("carol", source = "127.0.3.9")
        carol.await("Welcome")
        val seen = bob.await("joined")
        assertFalse("evil" in seen, seen)
    }

    @Test
    fun `a bad banner is hung up on and frees its place`() = withServer(maxConnections = 2) { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val notSsh = server.openSilentConnection("127.0.3.13")
        server.awaitBanner(notSsh)
        server.sendRaw(notSsh, "not ssh\r\n")
        server.awaitHangUp(notSsh)
        // The limit is 2, so Carol only gets in if the server has let go of the connection above.
        server.connect("carol", source = "127.0.3.14").await("Welcome")
        bob.await("carol")
    }

    @Test
    fun `a password login is refused and not logged and the key still works`() = withServer { server ->
        val client = server.connectWithoutLogin("alice", source = "127.0.3.15")
        assertFalse(client.tryPassword(REFUSED_PASSWORD))
        client.login()
        client.await("Welcome")
        val log = server.awaitLog("Connect;alice")
        assertFalse(REFUSED_PASSWORD in log, log)
    }

    @Test
    fun `exec is refused and the shell still works`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val client = server.connectWithoutLogin("sneaky", source = "127.0.3.16")
        client.authenticate()
        client.openChannel()
        assertFalse(client.tryExec("id"))
        // Carol comes after the refusal, so seeing her shows what the refusal led to.
        server.connect("carol", source = "127.0.3.17").await("Welcome")
        val seen = bob.await("carol")
        assertFalse("sneaky" in seen, seen)
        client.requestShell()
        client.await("Welcome")
        bob.await("sneaky")
    }

    @Test
    fun `too many login attempts are thrown out`() = withServer { server ->
        server.tryLoginsUntilRefused()
        server.awaitLog("Drop;TOO_MANY_AUTH_REQUESTS;127.0.0.1")
    }

    @Test
    fun `a flooder is thrown out and the others stay`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val flooder = server.connect("flooder", source = "127.0.3.12")
        flooder.await("Welcome")
        flooder.send((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "flood$it\r" })
        flooder.await("disconnected: too many messages")
        server.awaitLog("Drop;FLOODING;127.0.3.12")
        bob.await("flooder")
        bob.await("left")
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
    fun `typing into a busy room does not bring the server down`() = withServer { server ->
        val typer = server.connect("typer")
        typer.await("Welcome")
        val senders = (1..BUSY_ROOM_SENDERS).map { server.connect("s$it", source = "127.0.4.$it") }
        senders.forEach { it.await("Welcome") }
        repeat(BUSY_ROOM_SENDERS * MESSAGE_BURST) {
            typer.send("x")
            senders[it % BUSY_ROOM_SENDERS].send("m$it\r")
        }
        typer.await("m${BUSY_ROOM_SENDERS * MESSAGE_BURST - 1}")
    }

    @Test
    fun `what a client sends while the server is sending to it is not lost`() = withServer { server ->
        val reader = server.connect("reader")
        reader.await("Welcome")
        val talker = server.connect("talker", source = "127.0.4.100")
        talker.await("Welcome")
        val senders = (1..BUSY_ROOM_SENDERS).map { server.connect("s$it", source = "127.0.4.$it") }
        senders.forEach { it.await("Welcome") }
        val wanted = (1..MESSAGE_BURST).map { "<talker.$it>" }
        wanted.forEachIndexed { i, line ->
            repeat(BUSY_ROOM_SENDERS) { senders[it].send("noise$i\r") }
            talker.send("$line\r")
        }
        reader.awaitAll(wanted)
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
