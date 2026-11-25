@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import libssh.ssh_handle_key_exchange
import libssh.ssh_session
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import platform.posix.usleep

private val KEY_EXCHANGE_TIMEOUT = 5.seconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/**
 * Takes [client] through the SSH handshake against this server, the server's side done with `ssh_handle_key_exchange`
 * alone, and returns the server's session with the key exchange done and no login yet. The caller frees it with
 * [LoopbackServer.freeSession]. Fails if it takes longer than a few seconds.
 */
internal fun LoopbackServer.keyExchanged(client: RawClient): ssh_session {
    val start = TimeSource.Monotonic.markNow()
    var session: ssh_session? = null
    var isServerDone = false
    while (true) {
        val isClientDone = client.stepConnecting()
        session = session ?: acceptSessionOrNull()
        if (session != null && !isServerDone) isServerDone = ssh_handle_key_exchange(session) == SSH_OK
        if (isClientDone && isServerDone) return checkNotNull(session)
        check(start.elapsedNow() < KEY_EXCHANGE_TIMEOUT) { "the key exchange did not finish within $KEY_EXCHANGE_TIMEOUT" }
        usleep(TURN_PAUSE_MICROSECONDS)
    }
}

/** Accepts the connection a [TcpProbe] client has started, and returns the server's session for it, which the caller frees; fails if none waits. */
internal fun LoopbackServer.acceptProbe(): ssh_session = checkNotNull(acceptSessionOrNull()) { "no connection was waiting" }
