package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.internal.Chat
import io.github.dandidev.sshc.ssh.SshApi
import io.github.dandidev.sshc.visit.Visit

// The chat's events not shown yet, by user: the chat gives everyone's at once, and a test shows one visit at a time.
private val unshown = mutableMapOf<Fingerprint, MutableList<ChatEvent>>()

/** Puts a new, empty chat behind [ChatApi], so that a test starts with nobody in it. */
internal fun freshChat() {
    ChatApi.chat = Chat()
    unshown.clear()
}

/** Puts a new [FakeSshServer] behind [SshApi] and returns it. */
internal fun fakeSshServer(): FakeSshServer = FakeSshServer().also { SshApi.server = it }

/** Returns what the chat has for the user with [fingerprint] since the last call. */
internal fun takeChatEvents(fingerprint: Fingerprint): List<ChatEvent> {
    for ((user, events) in ChatApi.takeEvents()) unshown.getOrPut(user) { mutableListOf() } += events
    return unshown.remove(fingerprint).orEmpty()
}

/** Shows the visit what the chat has for its person, as the event loop does, which shows only when there is something. */
internal fun Visit.showEvents() {
    val events = takeChatEvents(fingerprint)
    if (events.isNotEmpty()) showEvents(events)
}
