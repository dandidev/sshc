package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.LoginEvent
import io.github.dandidev.sshc.ssh.LoginListener
import io.github.dandidev.sshc.ssh.LoginRejection

/** The program's side without the program: a test reads what it was told. */
internal class FakeLoginListener : LoginListener {
    /** Every event reported, in order. */
    val events = mutableListOf<LoginEvent>()
    val errors = mutableListOf<String>()

    /** The reasons of the logins that were dropped, in order. */
    val drops: List<LoginRejection> get() = events.filterIsInstance<LoginEvent.Rejected>().map { it.reason }

    override fun loginEvent(event: LoginEvent) {
        events += event
    }

    override fun error(text: String) {
        errors += text
    }
}
