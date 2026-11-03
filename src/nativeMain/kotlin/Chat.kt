package io.github.dandidev.sshc

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

enum class ChatColor(val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    companion object {
        fun named(name: String): ChatColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

data class Profile(val nick: String, val color: ChatColor)

// What happened in the chat, from one user's point of view.
// Carries the profile as it was at that moment, so later changes can't alter a past event.
sealed interface ChatEvent {
    data class Welcome(val user: Profile) : ChatEvent
    data class Joined(val user: Profile, val id: String) : ChatEvent
    data class Left(val user: Profile, val id: String) : ChatEvent
    data class Said(val user: Profile, val text: String) : ChatEvent
    data class Renamed(val oldNick: String, val id: String, val user: Profile) : ChatEvent
    data class NickTaken(val nick: String) : ChatEvent
    data class UnknownColor(val known: List<String>) : ChatEvent
    data class ColorSet(val name: String) : ChatEvent
}

// One participant of the chat: who they are, and what they haven't seen yet.
class ChatUser(val id: String, var profile: Profile) {
    private val pending = ArrayDeque<ChatEvent>()

    fun post(event: ChatEvent) {
        pending.addLast(event)
    }

    fun takePending(): List<ChatEvent> {
        val events = pending.toList()
        pending.clear()
        return events
    }
}
