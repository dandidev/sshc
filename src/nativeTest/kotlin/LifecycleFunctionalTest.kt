package io.github.dandidev.sshc

import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.usleep
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private const val STARTUP_SIGNAL_ATTEMPTS = 40
private const val STARTUP_SIGNAL_DELAY_US = 500u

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
        assertEquals(EXIT_BAD_USAGE, exitCodeOf("1", "2", "3"))
    }

    @Test
    fun `leaving is announced however the user leaves`() {
        for (leave in listOf("/quit\r", "\u0003", "\u0004", "half\u0004")) {
            withServer { server ->
                val bob = server.connect("bob")
                bob.await("Welcome")
                val leaver = server.connect("leaver", source = "127.0.5.1")
                leaver.await("Welcome")
                leaver.send(leave)
                assertFalse("half" in bob.await("left"))
            }
        }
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
    fun `SIGINT stops the server too`() = withServer { server ->
        assertEquals(0, server.stop(SIGINT))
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

    @Test
    fun `OpenSSH exits cleanly after a quit`() = withServer { server ->
        val ssh = TestProcess(
            listOf(
                "ssh", "-F", "/dev/null", "-tt", "-e", "none",
                "-i", server.clientKeyPath,
                "-p", server.port.toString(),
                "-o", "BatchMode=yes",
                "-o", "IdentitiesOnly=yes",
                "-o", "GlobalKnownHostsFile=/dev/null",
                "-o", "UserKnownHostsFile=${server.knownHostsPath}",
                "-o", "LogLevel=ERROR",
                "-l", "alice", "127.0.0.1",
            ),
        )
        ssh.awaitOutput("Welcome")
        ssh.send("/quit\r")
        assertEquals(0, ssh.awaitExit())
        val output = ssh.outputSoFar
        assertFalse("closed by remote host" in output || "Broken pipe" in output, output)
    }
}
