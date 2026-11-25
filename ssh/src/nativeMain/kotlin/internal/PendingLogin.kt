package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.LoginListener
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Generous enough for a user typing a key passphrase, which happens mid-login.
internal val LOGIN_TIMEOUT = 60.seconds

// Each signed request costs a signature check on the reactor thread.
internal const val MAX_AUTH_REQUESTS = 20

// One client's message burst must not hold up the reactor.
internal const val MAX_REQUESTS_PER_STEP = 16

/** Where a [PendingLogin] stands after a step; [Failed] means the connection itself is gone. */
internal sealed interface LoginProgress {
    data object InProgress : LoginProgress
    data object Failed : LoginProgress
    data class Rejected(val reason: LoginRejection) : LoginProgress
    data class Completed(
        val channel: SshChannel,
        val username: String,
        val fingerprint: String,
    ) : LoginProgress
}

/**
 * The login of one connection, a non-blocking state machine so that a slow client holds up nobody. It enforces
 * public keys only, a deadline and limits on requests. Reactor thread only.
 */
internal class PendingLogin(
    val session: SshSession,
    private val events: LoginListener,
    private val clock: () -> Duration,
) {
    /** What the login has established, each step holding exactly what it needs. */
    private sealed interface Phase {
        data object KeyExchange : Phase
        data class Authenticating(val requests: Int = 0) : Phase
        data class AwaitingChannel(val username: String, val fingerprint: String) : Phase
        data class AwaitingShell(
            val username: String,
            val fingerprint: String,
            val channel: SshChannel,
        ) : Phase
        data class Finished(val status: LoginProgress) : Phase
    }

    val ipAddress: String get() = session.ipAddress

    /** The time the login runs out if it isn't done. */
    val deadline: Duration = clock() + LOGIN_TIMEOUT
    private var phase: Phase = Phase.KeyExchange

    /** True if the last [step] stopped at its message budget, with more possibly queued. */
    var hasPendingWork = false
        private set

    /** Advances the login as far as the data so far allows, never waiting for more. */
    fun step(): LoginProgress {
        hasPendingWork = false
        if (clock() >= deadline) return LoginProgress.Rejected(LoginRejection.LOGIN_TIMEOUT).also(::finish)
        if (phase == Phase.KeyExchange) {
            when (val keyExchange = session.continueKeyExchange()) {
                KeyExchangeStatus.Done -> {
                    session.allowOnlyPublicKeyAuth()
                    phase = Phase.Authenticating()
                }
                KeyExchangeStatus.Pending -> return if (!session.isConnected) LoginProgress.Failed
                                                    else LoginProgress.InProgress
                is KeyExchangeStatus.Failed -> {
                    events.error("kex error: ${keyExchange.error}")
                    return LoginProgress.Failed
                }
            }
        }

        repeat(MAX_REQUESTS_PER_STEP) {
            // Null means "nothing queued yet" unless the connection is gone.
            val request = session.nextRequestOrNull()
                ?: return if (!session.isConnected) LoginProgress.Failed
                          else LoginProgress.InProgress
            handleRequest(request)
            (phase as? Phase.Finished)?.let { return it.status }
        }
        hasPendingWork = true
        return LoginProgress.InProgress
    }

    /** Closes an unfinished login. */
    fun close() = session.close()

    private fun finish(status: LoginProgress) {
        phase = Phase.Finished(status)
    }

    private fun handleRequest(request: SshRequest) {
        when (val current = phase) {
            is Phase.Authenticating -> authenticate(request, current)
            is Phase.AwaitingChannel -> openChannel(request, current)
            is Phase.AwaitingShell -> startShell(request, current)
            Phase.KeyExchange, is Phase.Finished -> session.rejectRequest()
        }
    }

    // Only public key requests count towards the limit: the others are refused at once, for nothing.
    private fun authenticate(request: SshRequest, auth: Phase.Authenticating) {
        if (request !is SshRequest.PublicKeyAuth) {
            session.rejectRequest()
            return
        }
        if (auth.requests >= MAX_AUTH_REQUESTS) {
            finish(LoginProgress.Rejected(LoginRejection.TOO_MANY_AUTH_REQUESTS))
            return
        }
        phase = auth.copy(requests = auth.requests + 1)
        when (request) {
            SshRequest.PublicKeyAuth.KeyQuery -> session.requestSignature()
            is SshRequest.PublicKeyAuth.SignedKey -> {
                session.acceptAuthentication()
                phase = Phase.AwaitingChannel(request.username, request.fingerprint)
            }
            SshRequest.PublicKeyAuth.Unreadable -> finish(LoginProgress.Failed)
            SshRequest.PublicKeyAuth.Unverified -> session.rejectRequest()
        }
    }

    private fun openChannel(request: SshRequest, open: Phase.AwaitingChannel) {
        if (request != SshRequest.SessionChannel) {
            session.rejectRequest()
            return
        }
        val channel = session.acceptChannelOrNull()
        if (channel == null) finish(LoginProgress.Failed)
        else phase = Phase.AwaitingShell(open.username, open.fingerprint, channel)
    }

    // Accepts only the shell: a refused pty keeps the client's terminal in line mode, so the server
    // gets whole lines instead of being woken for every key. After it, nobody takes the client's requests.
    private fun startShell(request: SshRequest, shell: Phase.AwaitingShell) {
        if (request == SshRequest.ShellRequest) {
            session.acceptShell()
            session.discardFurtherRequests()
            finish(LoginProgress.Completed(shell.channel, shell.username, shell.fingerprint))
        } else session.rejectRequest()
    }
}
