package io.github.dandidev.sshc

import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val EXIT_STARTUP_FAILED = 1
private const val EXIT_BAD_USAGE = 2
private const val EXIT_CRASHED = 3
private const val STARTUP_SIGNAL_ATTEMPTS = 40
private const val STARTUP_SIGNAL_DELAY_US = 500u
private val HANG_UP_AT_ONCE = 1.seconds

// More than the log queue holds, which is 1024 lines.
private const val LOG_LINES_OVER_QUEUE = 1100

/** Starting, stopping and leaving, as seen from outside the process. */
class LifecycleFunctionalTest {
    private fun exitCodeOf(vararg arguments: String) = TestProcess(listOf(SERVER_BINARY) + arguments).awaitExit()

    private fun nodeExitCodeOf(vararg arguments: String) = TestProcess(listOf(NODE_BINARY) + arguments).awaitExit()

    @Test
    fun `the standalone program refuses the options of a node`() {
        assertEquals(EXIT_BAD_USAGE, exitCodeOf("0", "/nonexistent/hostkey", "10", "--cluster-config", "/nonexistent/cluster.conf", "--node-config", "/nonexistent/node.conf"))
    }

    @Test
    fun `a node without its configs is a bad usage`() {
        assertEquals(EXIT_BAD_USAGE, nodeExitCodeOf("0", "/nonexistent/hostkey", "10"))
    }

    @Test
    fun `a node whose configs can't be read is a startup failure`() {
        assertEquals(EXIT_STARTUP_FAILED, nodeExitCodeOf("0", "/nonexistent/hostkey", "10", "--cluster-config", "/nonexistent/cluster.conf", "--node-config", "/nonexistent/node.conf"))
    }

    @Test
    fun `the standalone program holds no Raft and no link and the node program does`() {
        fun librariesOf(binary: String): String =
            TestProcess(listOf("ldd", binary)).also { it.awaitExit() }.outputSoFar
        val standalone = librariesOf(SERVER_BINARY)
        val node = librariesOf(NODE_BINARY)
        assertTrue("libssh" in standalone, standalone)
        listOf("libraft", "libsodium").forEach {
            assertFalse(it in standalone, "the standalone program is linked to $it:\n$standalone")
            assertTrue(it in node, "the node program is not linked to $it:\n$node")
        }
    }

    @Test
    fun `a busy port is a startup failure`() = withServer { server ->
        assertEquals(EXIT_STARTUP_FAILED, exitCodeOf(server.port.toString(), server.hostKeyPath))
    }

    @Test
    fun `a missing host key is a startup failure`() {
        assertEquals(EXIT_STARTUP_FAILED, exitCodeOf("0", "/nonexistent/hostkey"))
    }

    @Test
    fun `a server that cannot listen says why in the log`() {
        val server = TestProcess(listOf(SERVER_BINARY, "0", "/nonexistent/hostkey"))
        server.awaitOutput(" ERROR - - - listen error: ")
        assertEquals(EXIT_STARTUP_FAILED, server.awaitExit())
    }

    @Test
    fun `an exception nobody catches is logged with its trace before the server exits`() {
        // With 4 file descriptors the server can't open the pipe of its shutdown signal, and throws.
        val server = TestProcess(listOf("/bin/sh", "-c", "ulimit -n 4; exec \"\$0\" 0 /nonexistent/hostkey", SERVER_BINARY))
        server.awaitOutput(" ERROR - - - crash unhandled exception\n")
        server.awaitOutput("IllegalStateException: pipe failed")
        assertEquals(EXIT_CRASHED, server.awaitExit())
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
    fun `a new login with the same key is refused while the old one is open and the old one carries on`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val old = server.connect("alice", source = "127.0.5.4")
        old.await("Welcome")
        bob.await("joined")
        val new = server.connect("alice", source = "127.0.5.5")
        new.await("you are already logged in, please try again in a minute")
        new.awaitServerHangUp()
        bob.send("still here?\r")
        old.await("still here?")
        bob.send("/nick bob2\r")
        val bobSaw = bob.await("is now")
        assertFalse("left" in bobSaw, bobSaw)
        assertFalse("joined" in bobSaw, bobSaw)
    }

    @Test
    fun `a person who quit can log in again with the same key`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val first = server.connect("alice", source = "127.0.5.4")
        first.await("Welcome")
        bob.await("joined")
        first.send("/quit\r")
        bob.await("left")
        val second = server.connect("alice", source = "127.0.5.5")
        second.await("Welcome")
        bob.await("joined")
    }

    @Test
    fun `the log tells how a person came in and changed their nick and left`() = withServer { server ->
        val alice = server.connect("alice", source = "127.0.5.6")
        alice.await("Welcome")
        server.awaitLog("join accepted")
        alice.send("/nick carol\r")
        server.awaitLog("changed to 'carol'")
        alice.send("/quit\r")
        val log = server.awaitLog("leave quit")
        val key = "SHA256:\\S+"
        val lines = listOf(
            "${alice.address} $key 'alice' join accepted",
            "${alice.address} $key 'alice' nick changed to 'carol'",
            "${alice.address} $key 'carol' leave quit",
        )
        for (line in lines) assertTrue(Regex(line).containsMatchIn(log), "no '$line' in: $log")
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

    @Test
    fun `a client that quits and stays is hung up on at once and its nick is free`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        leaver.send("/quit\r")
        leaver.awaitServerHangUp(HANG_UP_AT_ONCE)
        bob.await("left")
        bob.send("/nick leaver\r")
        bob.await("is now")
    }

    @Test
    fun `a client that ends its input and stays is hung up on at once`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val leaver = server.connect("leaver", source = "127.0.5.1")
        leaver.await("Welcome")
        leaver.endInput()
        leaver.awaitServerHangUp(HANG_UP_AT_ONCE)
        bob.await("left")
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
    fun `a client whose connection is reset leaves no ghost and frees its nick`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val ghost = server.connect("ghost", source = "127.0.5.1")
        ghost.await("Welcome")
        ghost.reset()
        bob.await("left")
        bob.send("/nick ghost\r")
        bob.await("is now")
    }

    @Test
    fun `a vanished client leaves at once and frees its nick`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val ghost = server.connect("ghost", source = "127.0.5.1")
        ghost.await("Welcome")
        bob.await("joined")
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
        val log = server.awaitLog("stop server stopped")
        assertTrue(Regex("SHA256:\\S+ 'bob' leave server shutdown").containsMatchIn(log), log)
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
    fun `a stalled stdout does not stop the club even with a full log queue`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val alice = server.connect("alice")
        alice.await("Welcome")
        bob.await("alice")

        server.stallLog(source = "127.0.5.1")
        alice.send("still here\n")
        bob.await("still here")

        repeat(LOG_LINES_OVER_QUEUE) { server.makeLogLine(source = "127.0.5.1") }
        alice.send("and after the queue is full\n")
        bob.await("and after the queue is full")
        server.connect("carol", source = "127.0.5.2").await("Welcome")
        bob.await("carol")
    }

    @Test
    fun `a stalled stdout does not hold up the shutdown`() = withServer { server ->
        val alice = server.connect("alice")
        alice.await("Welcome")
        server.stallLog(source = "127.0.5.3")
        assertEquals(0, server.stop())
        alice.await("server shutting down")
    }

    private fun openSsh(server: TestServer, vararg options: String) = TestProcess(
        listOf(
            "ssh", "-F", "/dev/null", "-e", "none",
            "-i", server.clientKeyPathOf("alice"),
            "-p", server.port.toString(),
            "-o", "BatchMode=yes",
            "-o", "IdentitiesOnly=yes",
            "-o", "GlobalKnownHostsFile=/dev/null",
            "-o", "UserKnownHostsFile=${server.knownHostsPath}",
            "-o", "LogLevel=ERROR",
            "-l", "alice",
        ) + options + "127.0.0.1",
    )

    // The server closes without waiting for the client: OpenSSH says so, and still exits with the status it was told.
    private fun assertClosedByTheServer(ssh: TestProcess) {
        assertEquals(0, ssh.awaitExit())
        val output = ssh.awaitOutput("closed by remote host")
        assertFalse("Broken pipe" in output, output)
    }

    @Test
    fun `a client asking for a terminal is refused one and still gets in`() = withServer { server ->
        server.connectAskingForPty("alice").await("Welcome")
    }

    @Test
    fun `a quit has the server close and OpenSSH exits with status 0`() = withServer { server ->
        val ssh = openSsh(server)
        ssh.awaitOutput("Welcome")
        ssh.send("/quit\n")
        assertClosedByTheServer(ssh)
    }

    @Test
    fun `the end of input has the server close and OpenSSH exits with status 0`() = withServer { server ->
        val ssh = openSsh(server)
        ssh.awaitOutput("Welcome")
        ssh.closeInput()
        assertClosedByTheServer(ssh)
    }

    @Test
    fun `a script can send a message through OpenSSH`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val ssh = openSsh(server)
        ssh.send("from a script\n")
        ssh.closeInput()
        assertTrue("from a script" in bob.await("left"))
        assertClosedByTheServer(ssh)
    }
}
