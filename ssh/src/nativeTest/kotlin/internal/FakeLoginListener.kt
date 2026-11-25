package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginRejection
import io.github.dandidev.sshc.ssh.LoginListener

/** The program's side without the program: a test reads what it was told. */
internal class FakeLoginListener : LoginListener {
    val drops = mutableListOf<LoginRejection>()
    val errors = mutableListOf<String>()

    override fun loginRejected(ipAddress: String, reason: LoginRejection) {
        drops += reason
    }

    override fun error(text: String) {
        errors += text
    }
}
