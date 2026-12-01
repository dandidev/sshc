package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.terminal.Terminal
import io.github.dandidev.sshc.view.Notice
import io.github.dandidev.sshc.view.show
import io.github.dandidev.sshc.visitlog.VisitLog

private const val EXIT_STATUS_REFUSED = 1

/**
 * The one at the door, asked for each client that has logged in whether it comes in. It decides nothing itself: it gives [chat] a join, with a
 * color picked by [pickColor], and carries out the [Admission] the chat gives, a [Visit] for someone admitted, and a
 * line and a close for someone refused. The log is told either way. Reactor thread only.
 */
internal class Doorman(
    private val server: SshServer,
    private val chat: Chat,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    /** Returns the visit of [client] if the chat lets them in, or null: then the client is told why and closed. */
    fun admitOrNull(client: Client): Visit? {
        val fingerprint = Fingerprint(client.keyFingerprint)
        val log = VisitLog(client.address, fingerprint)
        val admission = chat.apply(ChatCommand.Join(fingerprint, client.username.toText(), pickColor()))
        check(admission is Admission) { "a join is answered with an admission" }
        log.joined(admission, client.username)
        val refusal = when (admission) {
            is Admission.Admitted -> return Visit(client.id, fingerprint, log, server, chat, floodGuard, pickColor)
            Admission.NickNotAllowed -> Notice.NickNotAllowed
            Admission.AlreadyIn -> Notice.AlreadyLoggedIn
            is Admission.NickTaken -> Notice.NickTaken(admission.nick)
        }
        refuse(client.id, refusal)
        return null
    }

    private fun refuse(client: ClientId, notice: Notice) {
        Terminal(output = server.outputTo(client)).show(notice)
        server.closeNow(client, exitStatus = EXIT_STATUS_REFUSED)
    }
}
