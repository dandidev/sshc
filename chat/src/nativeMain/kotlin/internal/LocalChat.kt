package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.JoinRefusal
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRefusal
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.text.Text

// How many of its last messages #main keeps, to show to whoever joins.
internal const val MAIN_ROOM_HISTORY_MESSAGES = 20

/**
 * The chat held in memory: its users, its room and the rules for the whole chat (who is admitted, free nicks,
 * colors). [apply] is the only way to change it. Reactor thread only.
 */
internal class LocalChat(reservedFirst: Char) : Chat {
    private val nickPolicy = NickPolicy(reservedFirst)
    private val mainRoom = Room(historyMessages = MAIN_ROOM_HISTORY_MESSAGES)
    private val users = mutableMapOf<Presence, User>() // one user for each presence, and one for each key
    private val outbox = Outbox()

    override fun takeEvents(): Map<Presence, List<ChatEvent>> = outbox.takeAll()

    override fun apply(command: ChatCommand) {
        when (command) {
            is ChatCommand.Join -> admit(command)
            is ChatCommand.Say -> users[command.presence]?.let { mainRoom.say(it, command.text) }
            is ChatCommand.ChangeNick -> users[command.presence]?.let { changeNick(it, command.wantedNick) }
            is ChatCommand.ChangeColor -> users[command.presence]?.let { changeColor(it, command.color) }
            is ChatCommand.LeaveChat -> users[command.presence]?.let(::leave)
        }
    }

    // The one place that decides who comes in: a name that isn't a nick as it is, a key that is in the chat already, and
    // a nick that is taken are refused, in that order; anyone else is a new user, welcomed, and announced to the others.
    private fun admit(command: ChatCommand.Join) {
        val problem = nickProblemOrNull(command.wantedNick)
        val refusal = when {
            problem == NickProblem.NOT_ALLOWED -> JoinRefusal.NickNotAllowed(nickPolicy.rules)
            command.presence in users || users.values.any { it.fingerprint == command.fingerprint } -> JoinRefusal.AlreadyIn
            problem == NickProblem.TAKEN -> JoinRefusal.NickTaken(command.wantedNick.toString())
            else -> null
        }
        if (refusal != null) {
            outbox.post(command.presence, ChatEvent.JoinRefused(refusal))
            return
        }
        val user = User(command.presence, command.fingerprint, Profile(command.wantedNick.toString(), command.color), outbox)
        users[command.presence] = user
        user.post(ChatEvent.Welcome(user.profile))
        mainRoom.join(user)
    }

    // Checked as at a join; the person's own nick passes the check, and asking for it changes nothing.
    private fun changeNick(user: User, wantedNick: Text) {
        val old = user.profile.nick
        val refusal = when (nickProblemOrNull(wantedNick, asker = user)) {
            NickProblem.NOT_ALLOWED -> NickRefusal.NotAllowed(nickPolicy.rules)
            NickProblem.TAKEN -> NickRefusal.Taken
            null -> if (wantedNick.toString() == old) NickRefusal.Unchanged else null
        }
        if (refusal != null) {
            user.post(ChatEvent.NickRefused(old, wantedNick.toString(), refusal))
            return
        }
        user.profile = user.profile.copy(nick = wantedNick.toString())
        mainRoom.announce(ChatEvent.NickChanged(old, user.fingerprint, user.profile))
    }

    private fun changeColor(user: User, color: NickColor) {
        user.profile = user.profile.copy(color = color)
        user.post(ChatEvent.ColorChanged(user.profile))
    }

    private fun leave(user: User) {
        users.remove(user.presence)
        mainRoom.leave(user)
        outbox.discard(user.presence) // someone gone is shown nothing more
    }

    // The one check of a wanted nick, at a join and at a wish for another one: [asker] is the person in the chat who
    // asks, whose own nick is no one else's.
    private fun nickProblemOrNull(nick: Text, asker: User? = null): NickProblem? = when {
        !nickPolicy.isAllowed(nick) -> NickProblem.NOT_ALLOWED
        users.values.any { it !== asker && it.profile.nick.equals(nick.toString(), ignoreCase = true) } -> NickProblem.TAKEN
        else -> null
    }

    // Why a wanted nick can't be had.
    private enum class NickProblem { NOT_ALLOWED, TAKEN }
}
