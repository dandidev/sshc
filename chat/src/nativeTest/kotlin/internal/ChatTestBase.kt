package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.Admission
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile
import kotlin.test.assertNotNull

/** Returns the fingerprint of the key of the user called [name]. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)

/** Returns the presence of the user called [name]. */
internal fun presence(name: String) = Presence(name.hashCode().toLong())

/** What the tests of the chat share: a chat, the users as a test follows them, and the commands every test applies. */
abstract class ChatTestBase {
    internal val chat = Chat(reservedFirst = '*')

    /** What the chat tells someone it refuses a name. */
    protected val rules = NickRules(MAX_NICK_LENGTH, reservedFirst = '*')
    private val shown = mutableMapOf<Presence, MutableList<ChatEvent>>()

    /** A user followed by their presence, with what the chat has for them. */
    protected inner class Person(val presence: Presence, val fingerprint: Fingerprint) {
        val profile: Profile
            get() = checkNotNull(chat.profileOrNull(presence)) { "${fingerprint.text} is not in the chat" }

        /** Returns what the chat had for this person since the last call. */
        fun takeEvents(): List<ChatEvent> {
            for ((key, events) in chat.takeEvents()) shown.getOrPut(key) { mutableListOf() } += events
            return shown.remove(presence).orEmpty()
        }
    }

    /** Asks the chat to let [wantedNick] in with the key [fingerprint], and returns what it made of that. */
    protected fun tryJoin(
        wantedNick: String,
        presence: Presence = presence(wantedNick),
        fingerprint: Fingerprint = fingerprint(wantedNick),
    ): Admission = chat.apply(ChatCommand.Join(presence, fingerprint, wantedNick, NickColor.RED)) as Admission

    protected fun join(
        wantedNick: String,
        presence: Presence = presence(wantedNick),
        fingerprint: Fingerprint = fingerprint(wantedNick),
    ): Person {
        tryJoin(wantedNick, presence, fingerprint)
        assertNotNull(chat.profileOrNull(presence), wantedNick)
        return Person(presence, fingerprint)
    }

    protected fun joined(wantedNick: String) = join(wantedNick).also { it.takeEvents() }

    protected fun say(user: Person, text: String) = chat.apply(ChatCommand.Say(user.presence, text))

    protected fun leave(user: Person) = chat.apply(ChatCommand.LeaveChat(user.presence))

    protected fun changeNick(user: Person, wantedNick: String) =
        chat.apply(ChatCommand.ChangeNick(user.presence, wantedNick))

    protected fun changeColor(user: Person, color: NickColor) =
        chat.apply(ChatCommand.ChangeColor(user.presence, color))
}
