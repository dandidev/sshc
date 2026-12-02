package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.text.Text

/** Returns the fingerprint of the key of the user called [name]. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)

/** Returns the presence of the user called [name]. */
internal fun presence(name: String) = Presence(name.hashCode().toLong())

/** What the tests of the chat share: a chat, the users as a test follows them, and the commands every test applies. */
abstract class ChatTestBase {
    internal val chat = Chat(reservedFirst = '*')

    /** What the chat tells someone it refuses a name. */
    protected val rules = NickRules(MAX_NICK_LENGTH, reservedFirst = '*')
    private val pending = mutableMapOf<Presence, MutableList<ChatEvent>>()
    private val profiles = mutableMapOf<Presence, Profile>()
    private val fingerprints = mutableMapOf<Presence, Fingerprint>()

    // Takes everything the chat has, keeps it by presence and follows how each person looks from what they were told.
    private fun drain() {
        for ((presence, events) in chat.takeEvents()) {
            pending.getOrPut(presence) { mutableListOf() } += events
            for (event in events) {
                when (event) {
                    is ChatEvent.Welcome -> profiles[presence] = event.profile
                    is ChatEvent.NickChanged -> if (event.fingerprint == fingerprints[presence]) profiles[presence] = event.profile
                    is ChatEvent.ColorChanged -> profiles[presence] = event.profile
                    else -> {}
                }
            }
        }
    }

    /** A person followed by their presence, with what the chat has told them. */
    protected inner class Person(val presence: Presence, val fingerprint: Fingerprint) {
        /** How the person looks, from what the chat has told them. */
        val profile: Profile
            get() {
                drain()
                return checkNotNull(profiles[presence]) { "${fingerprint.text} was not welcomed" }
            }

        /** Returns what the chat had for this person since the last call. */
        fun takeEvents(): List<ChatEvent> {
            drain()
            return pending.remove(presence).orEmpty()
        }
    }

    /** Asks the chat to let [wantedNick] in with the key [fingerprint]; what comes of it is the person's events. */
    protected fun tryJoin(
        wantedNick: String,
        presence: Presence = presence(wantedNick),
        fingerprint: Fingerprint = fingerprint(wantedNick),
    ): Person {
        fingerprints[presence] = fingerprint
        chat.apply(ChatCommand.Join(presence, fingerprint, Text.of(wantedNick), NickColor.RED))
        return Person(presence, fingerprint)
    }

    protected fun join(
        wantedNick: String,
        presence: Presence = presence(wantedNick),
        fingerprint: Fingerprint = fingerprint(wantedNick),
    ): Person = tryJoin(wantedNick, presence, fingerprint)

    protected fun joined(wantedNick: String) = join(wantedNick).also { it.takeEvents() }

    protected fun say(user: Person, text: String) = chat.apply(ChatCommand.Say(user.presence, text))

    protected fun leave(user: Person) = chat.apply(ChatCommand.LeaveChat(user.presence))

    protected fun changeNick(user: Person, wantedNick: String) =
        chat.apply(ChatCommand.ChangeNick(user.presence, Text.of(wantedNick)))

    protected fun changeColor(user: Person, color: NickColor) =
        chat.apply(ChatCommand.ChangeColor(user.presence, color))
}
