@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.Poller
import io.github.dandidev.sshc.ssh.internal.KeyExchangeStatus
import io.github.dandidev.sshc.ssh.internal.LibSshSession
import io.github.dandidev.sshc.ssh.internal.LibSshChannel
import io.github.dandidev.sshc.ssh.internal.SshRequest
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.usleep
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val STEP_TIMEOUT = 5.seconds
private const val TURN_PAUSE_MICROSECONDS = 1000u

/**
 * The program's own [LibSshSession] on the server's side of a loopback connection, with a [RawClient] on the other,
 * for the tests of what the wrapper does with libssh's results. It takes turns with the client on this thread, as the
 * client never blocks. It owns the client, and the poller and the server unless they came from the caller. Test thread only.
 */
internal class WrappedSession(
    val server: LoopbackServer = LoopbackServer(),
    val poller: Poller = Poller(),
    probesKeyFirst: Boolean = false,
    private val ownsShared: Boolean = true,
    user: ByteArray = RawClient.USER.encodeToByteArray(),
) {
    val client = RawClient(server.port, probesKeyFirst, user)

    /** The wrapper under test, made as the listener makes it: from a session libssh accepted. */
    val session: LibSshSession = run {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            client.stepConnecting()
            server.acceptSessionOrNull()?.let { return@run LibSshSession(it, poller) }
            check(start.elapsedNow() < STEP_TIMEOUT) { "no connection was accepted" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
        error("unreachable")
    }

    private var isSessionClosed = false

    /** Takes turns with the client until the key exchange is no longer pending, and returns how it ended. */
    fun awaitKeyExchange(): KeyExchangeStatus {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            client.stepConnecting()
            val status = session.continueKeyExchange()
            if (status != KeyExchangeStatus.Pending) return status
            check(start.elapsedNow() < STEP_TIMEOUT) { "the key exchange stayed pending" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
    }

    /** Takes turns with the client until the session has a request, and returns it, unanswered. */
    fun nextRequest(): SshRequest {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            client.step()
            session.nextRequestOrNull()?.let { return it }
            check(start.elapsedNow() < STEP_TIMEOUT) { "no request came" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
    }

    /**
     * Does the key exchange and the login the way the program's login does, and returns the channel, with the session
     * in the poller unless not [joinsPoller]; [discardFurtherRequests] is whether the program's call that discards later
     * requests is made too.
     */
    fun logIn(discardFurtherRequests: Boolean = true, joinsPoller: Boolean = true): LibSshChannel {
        check(awaitKeyExchange() == KeyExchangeStatus.Done) { "the key exchange failed" }
        session.allowOnlyPublicKeyAuth()
        var channel: LibSshChannel? = null
        var isShellAccepted = false
        while (!isShellAccepted) {
            when (nextRequest()) {
                is SshRequest.PublicKeyAuth.KeyQuery -> session.requestSignature()
                is SshRequest.PublicKeyAuth.SignedKey -> session.acceptAuthentication()
                SshRequest.SessionChannel -> channel = session.acceptChannelOrNull() as LibSshChannel?
                SshRequest.ShellRequest -> {
                    session.acceptShell()
                    isShellAccepted = true
                }
                else -> session.rejectRequest()
            }
        }
        val start = TimeSource.Monotonic.markNow()
        while (!client.isLoggedIn) {
            client.step()
            check(start.elapsedNow() < STEP_TIMEOUT) { "the client did not finish its login" }
            usleep(TURN_PAUSE_MICROSECONDS)
        }
        if (discardFurtherRequests) session.discardFurtherRequests()
        if (joinsPoller) session.joinPoller()
        return checkNotNull(channel)
    }

    /** Lets the client's side take a few turns, as a poll of the reactor would find it. */
    fun letClientAct(turns: Int = CLIENT_TURNS) {
        repeat(turns) {
            client.step()
            usleep(TURN_PAUSE_MICROSECONDS)
        }
    }

    /** Closes the session, as the program does when it ends a client; calling it again does nothing. */
    fun closeSession() {
        if (isSessionClosed) return
        isSessionClosed = true
        session.close()
    }

    /** Closes the session if it is not, the client, and the poller and the server if this owns them. */
    fun close() {
        closeSession()
        client.close()
        if (ownsShared) {
            poller.close()
            server.close()
        }
    }

    private companion object {
        const val CLIENT_TURNS = 5
    }
}

/** Runs [test] with a [WrappedSession], whose client asks about its key first if [probesKeyFirst], and closes it after. */
internal inline fun withWrappedSession(
    probesKeyFirst: Boolean = false,
    user: ByteArray = RawClient.USER.encodeToByteArray(),
    test: (WrappedSession) -> Unit,
) {
    val wrapped = WrappedSession(probesKeyFirst = probesKeyFirst, user = user)
    try {
        test(wrapped)
    } finally {
        wrapped.close()
    }
}
