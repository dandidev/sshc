package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.SshServerEvents
import kotlin.time.Duration

/**
 * The libssh server: the listening socket and the shared wait, and the owner of both.
 *
 * It puts together what [SshServer] promises: [SshListener] owns the `ssh_bind` and accepts clients,
 * [ActivityWatcher] owns the `ssh_event` that everything waits in, and every session it accepts is watched by
 * the same watcher; [Logins] runs their logins. It frees them in order: the logins in progress, out of the
 * watcher, then the event, then the bind.
 */
internal class LibSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
    events: SshServerEvents,
) : SshServer {
    private val watcher = ActivityWatcher()
    private val listener = SshListener(port, hostkey, watcher, events::onError)
    private val logins = Logins(listener::acceptOrNull, maxConnections, events, clock)
    private val watchedFds = mutableListOf<Int>()

    /** Binds the port and loads the host key, then wakes the wait for new clients. False means the server can't run. */
    fun tryListen(): Boolean {
        if (!listener.tryListen()) return false
        watchFd(listener.fd)
        return true
    }

    override fun waitForActivity(timeoutMs: Int) = watcher.waitForActivity(timeoutMs)

    override fun advanceLogins(): List<SshClient> = logins.advance()

    override val hasMoreLoginWork: Boolean get() = logins.hasMoreWork

    override fun wakeWhenReadable(fd: Int) = watchFd(fd)

    override fun close() {
        logins.close()
        watchedFds.forEach(watcher::unwatch)
        watcher.close()
        listener.close()
    }

    private fun watchFd(fd: Int) {
        watcher.watch(fd)
        watchedFds += fd
    }
}
