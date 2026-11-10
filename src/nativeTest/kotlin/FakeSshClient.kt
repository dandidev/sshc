package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.SshClient

/**
 * A logged-in client without libssh: a test decides who it is and whether its socket still works, and
 * reads what was sent on its [channel] and whether it was closed.
 */
internal class FakeSshClient(
    override val username: String = "alice",
    override val clientIp: String = "203.0.113.7",
) : SshClient {
    override val fingerprint = "SHA256:$username"
    override val channel = FakeSshChannel()
    override var isConnected = true

    var hasJoinedWatcher = false
        private set
    var isClosed = false
        private set

    override fun joinWatcher() {
        hasJoinedWatcher = true
    }

    override fun close() {
        isClosed = true
    }
}
