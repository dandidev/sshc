package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.visit.Visit

/**
 * A real chat that notes what it is given, and gives its events one user at a time: a chat gives everyone's at once,
 * and a test shows one visit at a time.
 */
internal class RecordingChat(private val chat: Chat = Chat(Screen.NOTICE_MARK)) : Chat by chat {
    /** The commands given to the chat, oldest first. */
    val applied = mutableListOf<ChatCommand>()

    private val unshown = mutableMapOf<Fingerprint, MutableList<ChatEvent>>()

    override fun apply(command: ChatCommand): CommandOutcome {
        applied += command
        return chat.apply(command)
    }

    /** Returns what the chat has for the user with [fingerprint] since the last call. */
    fun takeEvents(fingerprint: Fingerprint): List<ChatEvent> {
        for ((user, events) in takeEvents()) unshown.getOrPut(user) { mutableListOf() } += events
        return unshown.remove(fingerprint).orEmpty()
    }
}

/** Shows the visit what [chat] has for its person, as the event loop does, which shows only when there is something. */
internal fun Visit.showEvents(chat: RecordingChat) {
    val events = chat.takeEvents(fingerprint)
    if (events.isNotEmpty()) show(events)
}

/** Returns the fingerprint of the key that [name] logs in with, as [FakeClient] has it. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)
