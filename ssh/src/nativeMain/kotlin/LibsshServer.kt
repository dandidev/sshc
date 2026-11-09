package io.github.dandidev.sshc.ssh

/**
 * The libssh server: the listening socket and the shared wait, and the owner of both.
 *
 * It puts together what [SshServer] promises: [SshListener] owns the `ssh_bind` and accepts clients,
 * [ActivityWatcher] owns the `ssh_event` that everything waits in, and every session it accepts is watched by
 * the same watcher. It frees them in order: out of the watcher first, then the event, then the bind.
 */
internal class LibsshServer(port: String, hostkey: String, onError: (String) -> Unit) : SshServer {
    private val watcher = ActivityWatcher()
    private val listener = SshListener(port, hostkey, watcher, onError)
    private val watchedFds = mutableListOf<Int>()

    /** Binds the port and loads the host key, then wakes the wait for new clients. False means the server can't run. */
    fun tryListen(): Boolean {
        if (!listener.tryListen()) return false
        watchFd(listener.fd)
        return true
    }

    override fun waitForActivity(timeoutMs: Int) = watcher.waitForActivity(timeoutMs)

    override fun acceptOrNull(): ClientSession? = listener.acceptOrNull()

    override fun wakeWhenReadable(fd: Int) = watchFd(fd)

    override fun close() {
        watchedFds.forEach(watcher::unwatch)
        watcher.close()
        listener.close()
    }

    private fun watchFd(fd: Int) {
        watcher.watch(fd)
        watchedFds += fd
    }
}
