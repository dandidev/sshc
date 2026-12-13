@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.protection.MAX_REFUSED_IN_A_ROW
import io.github.dandidev.sshc.protection.MESSAGE_BURST
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.POLLIN
import platform.posix.poll
import platform.posix.pollfd
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val BUSY_ROOM_SENDERS = 12
private const val RESET_SOURCES = 16
private const val RESETS_PER_SOURCE = 10

private const val REFUSED_PASSWORD = "never-valid-password"

// The server's limit on requests to authenticate in one login, of any kind.
private const val MAX_AUTH_REQUESTS = 20

// Keeping each request would grow the server by about 68 MB. Not keeping them still moves it by about 8 MB.
private const val FLOODED_CHANNEL_OPENS = 200_000
private const val MAX_FLOOD_GROWTH_KIB = 30 * 1024L
private val FLOOD_TIMEOUT = 60.seconds

// The server gives a login 60 s; the test waits a little longer for the log line after it.
private val LOGIN_TIMEOUT_WAIT = 90.seconds

// A client that never reads takes the channel window (2 MiB) and then the queue's limit (256 KiB). The senders are limited to a burst and then one line a second, so many of
// them bring that in a minute or so; what they are sent is as much, so they read it.
private const val NOT_READING_SENDERS = 30
private const val NOT_READING_LINE_BYTES = 1000
private const val AWAIT_INPUT_MS = 100
private val NOT_READING_SEND_EVERY = 1.1.seconds // a little over the one line a second the server allows
private val NOT_READING_TIMEOUT = 180.seconds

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
    fun `connections over the given limit are dropped and those within it stay`() = withServer(maxConnections = 2) { server ->
        val first = server.openSilentConnection("127.0.3.5")
        val second = server.openSilentConnection("127.0.3.6")
        val third = server.openSilentConnection("127.0.3.7") // each from its own IP, so that only this limit can apply
        server.awaitLog("${localAddressOf(third)} - - login dropped: too many connections")
        server.loginOver(first, user = "first").await("Welcome")
        server.loginOver(second, user = "second").await("Welcome")
    }

    @Test
    fun `a name with control characters is thrown out and reaches nobody`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val hostile = server.connect("\u001b[2J\u0007evil\r\n* fake", source = "127.0.3.8")
        hostile.await("this name is not allowed")
        // The name reaches the log byte for byte, escaped, so that it shows and can't act on a terminal.
        val log = server.awaitLog(": nick not allowed")
        assertTrue("- join refused, username '\\x1b[2J\\x07evil\\x0d\\x0a* fake': nick not allowed" in log, log)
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
        val log = server.awaitLog("'alice' join accepted")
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
    fun `every password attempt is logged with the user name and the login's end too`() = withServer { server ->
        val client = server.connectWithoutLogin("alice", source = "127.0.3.18")
        assertFalse(client.tryPassword(REFUSED_PASSWORD))
        server.awaitLog("${client.address} - - auth password refused, username 'alice'")
        client.close()
        val log = server.awaitLog("${client.address} - - login failed: closed during login")
        assertFalse(REFUSED_PASSWORD in log, log)
    }

    @Test
    fun `a refused exec is logged with the user name`() = withServer { server ->
        val client = server.connectWithoutLogin("sneaky", source = "127.0.3.19")
        client.authenticate()
        client.openChannel()
        assertFalse(client.tryExec("id"))
        val log = server.awaitLog("request exec refused, username 'sneaky'\n")
        assertTrue(Regex("${client.address} SHA256:\\S+ - request exec refused, username 'sneaky'").containsMatchIn(log), log)
    }

    @Test
    fun `a connection that closes before SSH is logged with its address`() = withServer { server ->
        val socket = server.openSilentConnection("127.0.3.20")
        val address = localAddressOf(socket)
        server.closeConnection(socket)
        // libssh tells a client gone before the key exchange as a failed key exchange.
        server.awaitLog("$address - - login failed: key exchange failed ('Socket error: disconnected')")
    }

    @Test
    fun `a client that does not speak SSH is logged as a failed key exchange with libssh's explanation`() = withServer { server ->
        val socket = server.openSilentConnection("127.0.3.21")
        server.sendRaw(socket, "this is not an SSH client\r\n")
        val start = "${localAddressOf(socket)} - - login failed: key exchange failed ('"
        val log = server.awaitLog(start)
        val line = log.lines().single { start in it }
        assertTrue(line.substringAfter(start).removeSuffix("')").isNotBlank(), line)
    }

    @Test
    fun `too many login attempts are thrown out`() = withServer { server ->
        val address = server.tryLoginsUntilRefused()
        server.awaitLog("$address - - login dropped: too many auth requests")
    }

    @Test
    fun `too many password attempts are thrown out too`() = withServer { server ->
        val client = server.connectWithoutLogin("root", source = "127.0.3.22")
        repeat(MAX_AUTH_REQUESTS + 1) { client.tryPassword(REFUSED_PASSWORD) }
        server.awaitLog("${client.address} - - login dropped: too many auth requests")
    }

    @Test
    fun `a flooder is thrown out and the others stay`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val flooder = server.connect("flooder", source = "127.0.3.12")
        flooder.await("Welcome")
        flooder.send((1..MESSAGE_BURST + MAX_REFUSED_IN_A_ROW).joinToString("") { "flood$it\r" })
        flooder.await("disconnected: too many messages")
        server.awaitLog("leave dropped, flooding")
        bob.await("flooder")
        bob.await("left")
    }

    @Test
    fun `a name with an invisible character is refused and shows escaped in the log`() = withServer { server ->
        server.connect("a\u200Bb", source = "127.0.3.23").await("this name is not allowed")
        server.awaitLog("- join refused, username 'a\\xe2\\x80\\x8bb': nick not allowed")
    }

    @Test
    fun `a quote in a nick cannot end its quotes in the log`() = withServer { server ->
        server.connect("x' from nowhere")
        server.awaitLog("'x\\x27 from nowhere' join accepted")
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
    fun `a client that never reads is dropped for not reading and the others stay`() = withServer { server ->
        val frozen = server.connect("frozen", source = "127.0.5.1") // never reads anything
        val senders = (1..NOT_READING_SENDERS).map { server.connect("s$it", source = "127.0.7.$it") }
        val line = "${"x".repeat(NOT_READING_LINE_BYTES)}\r"
        senders.forEach { it.send(line.repeat(MESSAGE_BURST)) }

        val start = TimeSource.Monotonic.markNow()
        var nextSend = NOT_READING_SEND_EVERY
        while ("leave dropped, not reading" !in server.logSoFar) {
            assertTrue(start.elapsedNow() < NOT_READING_TIMEOUT, "nobody was dropped for not reading in $NOT_READING_TIMEOUT")
            if (start.elapsedNow() >= nextSend) {
                senders.forEach { it.send(line) }
                nextSend += NOT_READING_SEND_EVERY
            }
            awaitInput(senders)
            senders.forEach { sender -> while (sender.takeAvailableOrNull()?.isNotEmpty() == true) Unit }
        }

        frozen.awaitServerHangUp()
        senders.last().send("still here\r")
        senders.first().await("still here")
    }

    @Test
    fun `a login that goes no further is dropped after the login timeout`() = withServer { server ->
        val silent = server.openSilentConnection("127.0.5.3")
        server.awaitLog("${localAddressOf(silent)} - - login dropped: login timeout", LOGIN_TIMEOUT_WAIT)
        server.awaitHangUp(silent)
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

// Waits up to a moment until one of [clients] has something to read.
private fun awaitInput(clients: List<TestClient>) = memScoped {
    val fds = allocArray<pollfd>(clients.size)
    clients.forEachIndexed { i, client ->
        fds[i].fd = client.socketFd
        fds[i].events = POLLIN.toShort()
    }
    poll(fds, clients.size.convert(), AWAIT_INPUT_MS)
}
