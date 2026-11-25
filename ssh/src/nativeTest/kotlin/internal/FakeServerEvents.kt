package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginDropReason
import io.github.dandidev.sshc.ssh.SshServerEvents

/** The program's side without the program: a test reads what it was told. */
internal class FakeServerEvents : SshServerEvents {
    val drops = mutableListOf<LoginDropReason>()
    val errors = mutableListOf<String>()

    override fun onLoginDropped(clientIp: String, reason: LoginDropReason) {
        drops += reason
    }

    override fun onError(text: String) {
        errors += text
    }
}
