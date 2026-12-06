@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.ConnectionEvent
import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.rmdir
import platform.posix.unlink
import platform.posix.usleep

private val LOGIN_STEP_TIMEOUT = 5.seconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/** What makes a server of the program's, as its constructor does. */
internal typealias ServerFactory = (String, String, Int, List<Int>, () -> Duration) -> LibSshServer

/**
 * The program's own [LibSshServer] listening on a free loopback port with a host key of its own, for the tests of what
 * it joins and frees. Its clock stands still at [now] until a test moves it. It closes the server, the [wake] sockets
 * and removes the host key on [close]. Test thread only.
 */
internal class RunningServer(
    maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
    create: ServerFactory = ::LibSshServer,
) {
    private val directory = createTempDirectory()
    private val hostKeyPath = "$directory/hostkey"

    /** The port the server listens on. */
    val port: Int = freePort()

    /** What the server's clock says; a test moves it. */
    var now: Duration = Duration.ZERO

    /** The sockets whose watched end the server was given to wake on. */
    val wake = SocketPair()

    /** A second pair of sockets the server was given to wake on. */
    val otherWake = SocketPair()

    /** The server under test, listening. */
    val server: LibSshServer

    init {
        writeHostKey(hostKeyPath)
        server = create(port.toString(), hostKeyPath, maxConnections, listOf(wake.watched, otherWake.watched), { now })
        check(server.tryStart()) { "the server could not listen" }
    }

    /** Takes turns with [client] and the server until the login is done, and returns what the server reported of it. */
    fun logIn(client: RawClient): ConnectionEvent.Connected {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            client.step()
            server.awaitEvents(Duration.ZERO).filterIsInstance<ConnectionEvent.Connected>().firstOrNull()?.let { return it }
            check(start.elapsedNow() < LOGIN_STEP_TIMEOUT) { "the login did not finish within $LOGIN_STEP_TIMEOUT" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
    }

    /** Closes the server and removes the host key. */
    fun close() {
        server.stop()
        wake.close()
        otherWake.close()
        unlink(hostKeyPath)
        rmdir(directory)
    }

    private companion object {
        const val DEFAULT_MAX_CONNECTIONS = 10
    }
}

/** Runs [test] with a [RunningServer] of at most [maxConnections] connections, and closes it after. */
internal inline fun withRunningServer(maxConnections: Int = 10, test: (RunningServer) -> Unit) {
    val running = RunningServer(maxConnections)
    try {
        test(running)
    } finally {
        running.close()
    }
}
