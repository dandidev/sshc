@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.internal.FakeLoginListener
import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.rmdir
import platform.posix.unlink
import platform.posix.usleep
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val LOGIN_STEP_TIMEOUT = 5.seconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/**
 * The program's own [LibSshServer] listening on a free loopback port with a host key of its own, for the tests of what
 * it joins and frees. Its clock stands still at [now] so that a test sees the times it is told, and what it
 * reports is in [events] and [wakes]. It closes the server and removes the host key on [close]; the clients that
 * [logIn] handed over must be closed by the test before. Test thread only.
 */
internal class RunningServer(maxConnections: Int = DEFAULT_MAX_CONNECTIONS) {
    private val directory = createTempDirectory()
    private val hostKeyPath = "$directory/hostkey"

    /** The port the server listens on. */
    val port: Int = freePort()

    /** What the server told its program, in order. */
    val events = FakeLoginListener()

    /** The times the server asked the program to wake at, in order. */
    val wakes = mutableListOf<Duration>()

    /** What the server's clock says; a test moves it. */
    var now: Duration = Duration.ZERO

    /** The server under test, listening. */
    val server = LibSshServer(port.toString(), hostKeyPath.also { writeHostKey(it) }, maxConnections, { now }, events, wakes::add)

    init {
        check(server.tryStartListening()) { "the server could not listen" }
    }

    /** Takes turns with [client] and the server until the login is done, and returns the client the server handed over. */
    fun logIn(client: RawClient): ClientConnection {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            client.step()
            server.processLogins().firstOrNull()?.let { return it }
            check(start.elapsedNow() < LOGIN_STEP_TIMEOUT) { "the login did not finish within $LOGIN_STEP_TIMEOUT" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
    }

    /** Closes the server and removes the host key. */
    fun close() {
        server.stop()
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
