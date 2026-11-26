package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.log.quoted
import io.github.dandidev.sshc.ssh.RawUsername
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Generous enough for a user typing a key passphrase, which happens mid-login.
internal val LOGIN_TIMEOUT = 60.seconds

// Every request to authenticate counts, as OpenSSH's MaxAuthTries does, so that a client can't try passwords for the
// whole login; a signed one also costs a signature check on the reactor thread.
internal const val MAX_AUTH_REQUESTS = 20

// One client's message burst must not hold up the reactor.
internal const val MAX_REQUESTS_PER_STEP = 16

private const val UNREADABLE_KEY = "a verified key without a readable user name or fingerprint"
private const val CHANNEL_NOT_OPENED = "the session channel could not be opened"

/** Where a login ended that broke no rule and handed over no client, with the [words] the log says it in. */
internal enum class LoginEnd(val words: String) {
    /** The client went away before the key exchange was done, as a port scan does. */
    CLOSED_BEFORE_SSH("closed before SSH"),

    /** The key exchange failed, as with a client that doesn't speak SSH or shares no algorithm. */
    KEX_FAILED("key exchange failed"),

    /** The client went away after the key exchange. */
    CLOSED_DURING_LOGIN("closed during login"),

    /** The server couldn't go on: a verified key it couldn't read, or a channel it couldn't open. */
    LOGIN_ERROR("login error"),
}

/** Why the server threw a client out during its login, with the [words] the log says it in. */
internal enum class LoginRejection(val words: String) {
    TOO_MANY_CONNECTIONS("too many connections"),
    LOGIN_TIMEOUT("login timeout"),
    TOO_MANY_AUTH_REQUESTS("too many auth requests"),
}

/** Where a [PendingLogin] stands after a step; [Failed] and [Rejected] end it without a client. */
internal sealed interface LoginProgress {
    data object InProgress : LoginProgress
    data class Failed(val end: LoginEnd, val error: String?) : LoginProgress
    data class Rejected(val reason: LoginRejection) : LoginProgress
    data class Completed(
        val channel: SshChannel,
        val username: RawUsername,
        val fingerprint: String,
    ) : LoginProgress
}

/**
 * The login of one connection, a non-blocking state machine so that a slow client holds up nobody. It enforces
 * public keys only, a deadline and limits on requests, and logs every request to authenticate and every request it
 * refuses after that. Reactor thread only.
 */
internal class PendingLogin(
    val session: SshSession,
    private val clock: () -> Duration,
) {
    /** What the login has established, each step holding exactly what it needs. */
    private sealed interface Phase {
        data object KeyExchange : Phase
        data class Authenticating(val requests: Int = 0) : Phase
        data class AwaitingChannel(val username: RawUsername, val fingerprint: String) : Phase
        data class AwaitingShell(
            val username: RawUsername,
            val fingerprint: String,
            val channel: SshChannel,
        ) : Phase
        data class Finished(val status: LoginProgress) : Phase
    }

    val clientAddress: String get() = session.clientAddress

    /** The time the login runs out if it isn't done. */
    val deadline: Duration = clock() + LOGIN_TIMEOUT
    private var phase: Phase = Phase.KeyExchange

    /** The fingerprint of the key the client has proven it holds, or null if it has proven none; kept once the login ends. */
    var fingerprint: String? = null
        private set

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
                KeyExchangeStatus.Pending -> return if (!session.isConnected) {
                    LoginProgress.Failed(LoginEnd.CLOSED_BEFORE_SSH, session.lastError)
                } else LoginProgress.InProgress
                is KeyExchangeStatus.Failed -> return LoginProgress.Failed(LoginEnd.KEX_FAILED, keyExchange.error)
            }
        }

        repeat(MAX_REQUESTS_PER_STEP) {
            // Null means "nothing queued yet" unless the connection is gone.
            val request = session.nextRequestOrNull()
                ?: return if (!session.isConnected) LoginProgress.Failed(LoginEnd.CLOSED_DURING_LOGIN, session.lastError)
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

    // Anything but a request to authenticate, such as asking for the authentication service, is answered no unreported.
    private fun authenticate(request: SshRequest, auth: Phase.Authenticating) {
        if (request !is SshRequest.Auth) {
            session.rejectRequest()
            return
        }
        if (auth.requests >= MAX_AUTH_REQUESTS) {
            finish(LoginProgress.Rejected(LoginRejection.TOO_MANY_AUTH_REQUESTS))
            return
        }
        phase = auth.copy(requests = auth.requests + 1)
        when (request) {
            is SshRequest.PasswordAuth -> {
                session.rejectRequest()
                logAuth(request.username, "password refused")
            }
            is SshRequest.OtherAuthMethod -> {
                session.rejectRequest()
                logAuth(request.username, "method refused")
            }
            is SshRequest.PublicKeyAuth.KeyQuery -> {
                session.requestSignature()
                logAuth(request.username, "key offered")
            }
            is SshRequest.PublicKeyAuth.SignedKey -> {
                session.acceptAuthentication()
                fingerprint = request.fingerprint
                logAuth(request.username, "key accepted")
                phase = Phase.AwaitingChannel(request.username, request.fingerprint)
            }
            SshRequest.PublicKeyAuth.Unreadable -> finish(LoginProgress.Failed(LoginEnd.LOGIN_ERROR, UNREADABLE_KEY))
            is SshRequest.PublicKeyAuth.Unverified -> {
                session.rejectRequest()
                logAuth(request.username, "key refused")
            }
        }
    }

    private fun openChannel(request: SshRequest, open: Phase.AwaitingChannel) {
        if (request != SshRequest.SessionChannel) {
            refuse(request, open.username)
            return
        }
        val channel = session.acceptChannelOrNull()
        if (channel == null) finish(LoginProgress.Failed(LoginEnd.LOGIN_ERROR, session.lastError ?: CHANNEL_NOT_OPENED))
        else phase = Phase.AwaitingShell(open.username, open.fingerprint, channel)
    }

    // Accepts only the shell: a refused pty keeps the client's terminal in line mode, so the server
    // gets whole lines instead of being woken for every key. After it, nobody takes the client's requests.
    private fun startShell(request: SshRequest, shell: Phase.AwaitingShell) {
        if (request == SshRequest.ShellRequest) {
            session.acceptShell()
            session.discardFurtherRequests()
            finish(LoginProgress.Completed(shell.channel, shell.username, shell.fingerprint))
        } else refuse(request, shell.username)
    }

    private fun refuse(request: SshRequest, username: RawUsername) {
        session.rejectRequest()
        val refused = if (request == SshRequest.ExecRequest) "exec refused" else "refused"
        log(SshLogEvent.REQUEST, refused, username)
    }

    private fun logAuth(username: RawUsername, result: String) = log(SshLogEvent.AUTH, result, username)

    private fun log(event: SshLogEvent, result: String, username: RawUsername) {
        val message = "$result, username ${quoted(username.toBytes())}"
        Log.info(event, message, address = clientAddress, fingerprint = fingerprint)
    }
}
