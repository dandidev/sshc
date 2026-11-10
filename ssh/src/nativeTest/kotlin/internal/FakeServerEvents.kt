package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshServerEvents

/** The program's side without the program: a test decides who may connect, and reads what it was told. */
internal class FakeServerEvents : SshServerEvents {
    /** One call to [mayConnect]: who asked, and the counts it was given. */
    data class ConnectRequest(val clientIp: String, val connectionsFromIp: Int, val totalConnections: Int)

    /** The answer [mayConnect] gives. */
    var isConnectAllowed = true

    val connectRequests = mutableListOf<ConnectRequest>()
    val authenticated = mutableListOf<String>()
    val drops = mutableListOf<LoginDropReason>()
    val errors = mutableListOf<String>()

    override fun mayConnect(clientIp: String, connectionsFromIp: Int, totalConnections: Int): Boolean {
        connectRequests += ConnectRequest(clientIp, connectionsFromIp, totalConnections)
        return isConnectAllowed
    }

    override fun onAuthenticated(username: String, fingerprint: String) {
        authenticated += "$username $fingerprint"
    }

    override fun onLoginDropped(clientIp: String, reason: LoginDropReason) {
        drops += reason
    }

    override fun onError(text: String) {
        errors += text
    }
}
