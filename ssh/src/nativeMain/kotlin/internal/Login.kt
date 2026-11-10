package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshChannel
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Generous enough for a user typing a key passphrase, which happens mid-login.
internal val LOGIN_TIMEOUT = 60.seconds

// Each signed request costs a signature check on the reactor thread.
internal const val MAX_AUTH_REQUESTS = 20

// One client's message burst must not hold up the reactor.
internal const val MAX_SSH_MESSAGES_PER_ROUND = 16

/**
 * Where a [Login] stands after a step.
 *
 * It gives [Logins] one exhaustive answer to act on. [Ready] carries what the finished login
 * established, [Dropped] says which rule the client broke, and [Failed] means the connection itself is gone.
 */
internal sealed interface LoginStatus {
    data object Pending : LoginStatus
    data object Failed : LoginStatus
    data class Dropped(val reason: LoginDropReason) : LoginStatus
    data class Ready(
        val channel: SshChannel,
        val username: String,
        val fingerprint: String,
    ) : LoginStatus
}

/**
 * The non-blocking login of one connection: key exchange, authentication, channel and shell.
 *
 * It exists so that a slow or silent client can't hold up anyone else: [Logins] calls [advance]
 * whenever there's data, and it never waits for more. It also enforces the login's own rules: public keys
 * only, a deadline, and limits on requests. It tells [events] about a key exchange that failed and a user
 * who authenticated. Reactor thread only.
 */
internal class Login(
    val session: SshSession,
    private val events: SshServerEvents,
    private val clock: () -> Duration,
) {
    /** What the login has established so far: each step holds exactly what it needs. */
    private sealed interface Phase {
        data object KeyExchange : Phase
        data class Auth(val requests: Int = 0) : Phase
        data class ChannelOpen(val username: String, val fingerprint: String) : Phase
        data class Shell(
            val username: String,
            val fingerprint: String,
            val channel: SshChannel,
        ) : Phase
        data class Ended(val status: LoginStatus) : Phase
    }

    /** The client's numeric address. */
    val clientIp: String get() = session.clientIp

    private val deadline = clock() + LOGIN_TIMEOUT
    private var phase: Phase = Phase.KeyExchange

    /** True if the last [advance] stopped at its message budget, with more possibly queued. */
    var hasMoreWork = false
        private set

    /** Does whatever the client's data so far allows, without ever waiting for more. */
    fun advance(): LoginStatus {
        hasMoreWork = false
        if (clock() >= deadline) return LoginStatus.Dropped(LoginDropReason.LOGIN_TIMEOUT).also(::end)
        if (phase == Phase.KeyExchange) {
            when (val keyExchange = session.continueKeyExchange()) {
                KeyExchangeStatus.Done -> {
                    session.allowOnlyPublicKeyAuth()
                    phase = Phase.Auth()
                }
                KeyExchangeStatus.Pending -> return if (!session.isConnected) LoginStatus.Failed
                                                    else LoginStatus.Pending
                is KeyExchangeStatus.Failed -> {
                    events.onError("kex error: ${keyExchange.error}")
                    return LoginStatus.Failed
                }
            }
        }

        repeat(MAX_SSH_MESSAGES_PER_ROUND) {
            // Null means "nothing queued yet" unless the connection is gone.
            val request = session.nextRequestOrNull()
                ?: return if (!session.isConnected) LoginStatus.Failed
                          else LoginStatus.Pending
            handle(request)
            (phase as? Phase.Ended)?.let { return it.status }
        }
        hasMoreWork = true
        return LoginStatus.Pending
    }

    /** Closes an unfinished login. */
    fun close() = session.close()

    private fun end(status: LoginStatus) {
        phase = Phase.Ended(status)
    }

    private fun handle(request: SshRequest) {
        when (val current = phase) {
            is Phase.Auth -> handleAuth(request, current)
            is Phase.ChannelOpen -> handleChannelOpen(request, current)
            is Phase.Shell -> handleShell(request, current)
            Phase.KeyExchange, is Phase.Ended -> session.refuse()
        }
    }

    // Only public key requests count towards the limit: the others are refused at once, for nothing.
    private fun handleAuth(request: SshRequest, auth: Phase.Auth) {
        if (request !is SshRequest.PublicKeyAuth) {
            session.refuse()
            return
        }
        if (auth.requests >= MAX_AUTH_REQUESTS) {
            end(LoginStatus.Dropped(LoginDropReason.TOO_MANY_AUTH_REQUESTS))
            return
        }
        phase = auth.copy(requests = auth.requests + 1)
        when (request) {
            SshRequest.PublicKeyAuth.Probe -> session.askForSignature()
            is SshRequest.PublicKeyAuth.Signed -> {
                session.acceptAuth()
                events.onAuthenticated(request.username, request.fingerprint)
                phase = Phase.ChannelOpen(request.username, request.fingerprint)
            }
            SshRequest.PublicKeyAuth.Unreadable -> end(LoginStatus.Failed)
            SshRequest.PublicKeyAuth.Unverified -> session.refuse()
        }
    }

    private fun handleChannelOpen(request: SshRequest, open: Phase.ChannelOpen) {
        if (request != SshRequest.SessionChannel) {
            session.refuse()
            return
        }
        val channel = session.acceptChannelOrNull()
        if (channel == null) end(LoginStatus.Failed)
        else phase = Phase.Shell(open.username, open.fingerprint, channel)
    }

    // Accepts only the shell: a refused pty keeps the client's terminal in line mode, so the server
    // gets whole lines instead of being woken for every key. After it, nobody takes the client's requests.
    private fun handleShell(request: SshRequest, shell: Phase.Shell) {
        if (request == SshRequest.Shell) {
            session.acceptShell()
            session.discardRequests()
            end(LoginStatus.Ready(shell.channel, shell.username, shell.fingerprint))
        } else session.refuse()
    }
}
