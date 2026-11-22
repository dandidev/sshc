@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_disconnect

/** Runs [test] with a loopback server, a client logged in to it and the server's session for it, outside any event, and closes them after. */
internal inline fun withLoggedInSession(test: (LoopbackServer, RawClient, LoggedInSession) -> Unit) {
    val server = LoopbackServer()
    val client = RawClient(server.port)
    try {
        val session = server.logIn(client)
        try {
            test(server, client, session)
        } finally {
            ssh_disconnect(session.handle)
            server.freeSession(session.handle)
        }
    } finally {
        client.close()
        server.close()
    }
}
