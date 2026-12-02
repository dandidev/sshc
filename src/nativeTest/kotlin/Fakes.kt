package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.Nick
import io.github.dandidev.sshc.chat.Presence
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.visit.ChatEvents
import io.github.dandidev.sshc.visit.Visit

/** A real chat that notes what it is given; its [events] give one user's at a time, as a test shows one visit at a time. */
internal class RecordingChat(private val chat: Chat = Chat()) : Chat by chat {
    /** The commands given to the chat, oldest first. */
    val applied = mutableListOf<ChatCommand>()

    /** What the chat has said, which the visits and the doorman take from. */
    val events = ChatEvents(chat)

    override fun apply(command: ChatCommand) {
        applied += command
        chat.apply(command)
    }

    /** Returns what the chat has for [presence] since the last call. */
    fun takeEvents(presence: Presence): List<ChatEvent> = events.takeFor(presence)
}

/** Shows the visit what [chat] has for its person, as the event loop does, which shows only when there is something. */
internal fun Visit.showEvents(chat: RecordingChat) {
    val events = chat.takeEvents(presence)
    if (events.isNotEmpty()) show(events)
}

/** Returns [name] as a nick, which it must be. */
internal fun nick(name: String) = checkNotNull(Nick.ofOrNull(Text.of(name), Screen.NOTICE_MARK)) { name }

/** Returns the fingerprint of the key that [name] logs in with, as [FakeClient] has it. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)

/** Returns the presence of [name] in a chat of its own, which the program's tests use where no client is involved. */
internal fun presence(name: String) = Presence(name.hashCode().toLong())
