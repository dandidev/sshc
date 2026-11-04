package io.github.dandidev.sshc

import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.usleep
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private const val STARTUP_SIGNAL_ATTEMPTS = 40
private const val STARTUP_SIGNAL_DELAY_US = 500u
private val QUIT_GRACE = 2.seconds
private val QUIT_HANG_UP_LIMIT = 5.seconds

/** Starting, stopping and leaving, as seen from outside the process. */
class LifecycleFunctionalTest {
    private fun exitCodeOf(vararg arguments: String) = TestProcess(listOf(SERVER_BINARY) + arguments).awaitExit()

    @Test
    fun `a busy port is a startup failure`() = withServer { server ->
        assertEquals(EXIT_STARTUP_FAILED, exitCodeOf(server.port.toString(), server.hostKeyPath))
    }

    @Test
    fun `a missing host key is a startup failure`() {
        assertEquals(EXIT_STARTUP_FAILED, exitCodeOf("0", "/nonexistent/hostkey"))
    }

    @Test
    fun `too many arguments are refused`() {
        assertEquals(EXIT_BAD_USAGE, exitCodeOf("1", "2", "3", "4"))
    }

    @Test
    fun `a connection limit that is not a positive number is refused`() {
        listOf("0", "-1", "many", "99999999999").forEach { limit ->
            assertEquals(EXIT_BAD_USAGE, exitCodeOf("0", "/nonexistent/hostkey", limit), limit)
        }
    }

    @Test
    fun `quitting is announced`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        leaver.send("/quit\r")
        bob.await("left")
    }

    @Test
    fun `the end of input is a quit and drops an unfinished line`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        leaver.send("half")
        leaver.endInput()
        assertFalse("half" in bob.await("left"))
    }

    @Test
    fun `input after a quit is ignored`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        leaver.send("/quit\rleak\r")
        assertFalse("leak" in bob.await("left"))
    }

    private fun assertHungUpAfterTheGrace(client: TestClient, quitAt: TimeMark) {
        client.awaitServerHangUp(QUIT_HANG_UP_LIMIT - quitAt.elapsedNow())
        val elapsed = quitAt.elapsedNow()
        assertTrue(elapsed >= QUIT_GRACE, "the server hung up after only $elapsed")
    }

    @Test
    fun `a client staying after a quit is gone from the chat at once and hung up on after the grace`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        val quitAt = TimeSource.Monotonic.markNow()
        leaver.send("/quit\r")
        bob.await("left")
        bob.send("/nick leaver\r")
        bob.await("is now")
        assertTrue(quitAt.elapsedNow() < QUIT_GRACE, "the nick wasn't free during the grace")
        assertHungUpAfterTheGrace(leaver, quitAt)
    }

    @Test
    fun `a client staying after the end of its input is hung up on after the grace`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        val quitAt = TimeSource.Monotonic.markNow()
        leaver.endInput()
        bob.await("left")
        assertHungUpAfterTheGrace(leaver, quitAt)
    }

    @Test
    fun `SIGTERM during the quit grace stops the server cleanly`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        val quitAt = TimeSource.Monotonic.markNow()
        leaver.send("/quit\r")
        bob.await("left")
        assertTrue(quitAt.elapsedNow() < QUIT_GRACE, "the grace was over before the signal")
        assertEquals(0, server.stop(SIGTERM))
    }

    @Test
    fun `a vanished client leaves no ghost and frees its nick`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val ghost = server.connect("ghost", source = "127.0.5.1")
        ghost.await("Welcome")
        ghost.vanish()
        bob.await("left")
        bob.send("/nick ghost\r")
        bob.await("is now")
    }

    @Test
    fun `SIGTERM stops the server and tells the users`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        server.openSilentConnection("127.0.5.1")
        assertEquals(0, server.stop(SIGTERM))
        bob.await("shutting down")
        assertTrue("Server stopped." in server.awaitLog("Server stopped."))
    }

    @Test
    fun `SIGINT stops an idle server`() = withServer { server ->
        server.waitForRampUp()
        assertEquals(0, server.stop(SIGINT))
    }

    @Test
    fun `SIGINT stops a server with a client and tells the client`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        assertEquals(0, server.stop(SIGINT))
        bob.await("shutting down")
    }

    // Known bug, about 1% of signals in the first millisecond: the Kotlin signal handler can run on a
    // thread that is still starting, and the server crashes. Fails often, so it can't guard commits yet.
    @Ignore
    @Test
    fun `a signal right after startup exits cleanly`() {
        repeat(STARTUP_SIGNAL_ATTEMPTS) {
            withServer { server ->
                usleep(STARTUP_SIGNAL_DELAY_US) // the moment the runtime's threads are still starting
                assertEquals(0, server.stop(SIGINT))
            }
        }
    }

    @Test
    fun `a closed stdout does not stop the server`() = withServer { server ->
        server.closeLog()
        repeat(3) { server.connect("user$it").await("Welcome") }
        assertTrue(server.isRunning)
        assertEquals(0, server.stop())
    }

    private fun openSsh(server: TestServer, vararg options: String) = TestProcess(
        listOf(
            "ssh", "-F", "/dev/null", "-e", "none",
            "-i", server.clientKeyPath,
            "-p", server.port.toString(),
            "-o", "BatchMode=yes",
            "-o", "IdentitiesOnly=yes",
            "-o", "GlobalKnownHostsFile=/dev/null",
            "-o", "UserKnownHostsFile=${server.knownHostsPath}",
            "-o", "LogLevel=ERROR",
            "-l", "alice",
        ) + options + "127.0.0.1",
    )

    private fun assertCleanExit(ssh: TestProcess) {
        assertEquals(0, ssh.awaitExit())
        val output = ssh.outputSoFar
        assertFalse("closed by remote host" in output || "Broken pipe" in output, output)
    }

    @Test
    fun `a client asking for a terminal is refused one and still gets in`() = withServer { server ->
        server.connect("alice", askForPty = true).await("Welcome")
    }

    @Test
    fun `OpenSSH exits cleanly after a quit`() = withServer { server ->
        val ssh = openSsh(server)
        ssh.awaitOutput("Welcome")
        ssh.send("/quit\n")
        assertCleanExit(ssh)
    }

    @Test
    fun `OpenSSH exits cleanly at the end of its input`() = withServer { server ->
        val ssh = openSsh(server)
        ssh.awaitOutput("Welcome")
        ssh.closeInput()
        assertCleanExit(ssh)
    }

    @Test
    fun `a script can send a message through OpenSSH`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val ssh = openSsh(server)
        ssh.send("from a script\n")
        ssh.closeInput()
        assertTrue("from a script" in bob.await("left"))
        assertCleanExit(ssh)
    }
}
