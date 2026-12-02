package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.Nick
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.visitlog.VisitLog

private const val EXIT_STATUS_REFUSED = 1

/**
 * The one at the door, asked for each client that has logged in whether it comes in. A name that is no nick it
 * refuses itself, as that needs no one else; otherwise it gives [chat] a join, with a color picked by [pickColor], and
 * carries out the answer the chat gives in [events]: a [Visit] for someone welcomed, and a line and a close for someone
 * refused. The log is told either way. Reactor thread only.
 */
internal class Doorman(
    private val server: SshServer,
    private val chat: Chat,
    private val events: ChatEvents,
    private val floodGuard: FloodGuard,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    /** Returns the visit of [client] if the chat lets them in, or null: then the client is told why and closed. */
    fun admitOrNull(client: Client): Visit? {
        val fingerprint = Fingerprint(client.keyFingerprint, client.shortKeyFingerprint)
        val log = VisitLog(client.address, fingerprint)
        val nick = Nick.ofOrNull(client.username, Screen.NOTICE_MARK)
        if (nick == null) {
            log.refusedName(client.username)
            refuse(client.id) { it.tell(Notice.NickNotAllowed(Nick.rules(Screen.NOTICE_MARK))) }
            return null
        }
        val presence = client.id.presence()
        chat.apply(ChatCommand.Join(presence, fingerprint, nick, pickColor()))
        val answer = events.takeFor(presence)
        return when (val first = answer.first()) { // the chat answers a join with the welcome or the refusal first
            is ChatEvent.Welcome -> {
                log.welcomed(first)
                Visit(client.id, fingerprint, first.profile, log, server, chat, events, floodGuard, pickColor)
                    .also { it.show(answer) }
            }
            is ChatEvent.JoinRefused -> {
                log.refused(first.refusal, client.username)
                refuse(client.id) { it.reply(answer) }
                null
            }
            else -> error("a join is answered with a welcome or a refusal first")
        }
    }

    // The client is told why on a screen of its own, which [tell] writes to, and closed.
    private fun refuse(client: ClientId, tell: (Screen) -> Unit) {
        tell(Screen(server.outputTo(client)))
        server.closeNow(client, exitStatus = EXIT_STATUS_REFUSED)
    }
}
