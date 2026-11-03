package io.github.dandidev.sshc

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

/**
 * The colors a user can pick for their name.
 *
 * It names them by meaning, so that only the rendering has to know how a terminal shows a color.
 */
enum class ChatColor(val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    companion object {
        fun named(name: String): ChatColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

/**
 * How a user appears to others at a given moment.
 *
 * It's immutable, so an event can keep the name and color its sender had when it happened.
 */
data class Profile(val nick: String, val color: ChatColor)

/**
 * What happened in the chat, from one user's point of view.
 *
 * It keeps the chat logic free of terminal text: [Hub] decides what happened, `render` how it looks.
 * Each event carries the profile as it was at that moment, so later changes can't alter a past event.
 */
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

/**
 * One participant of the chat: who they are, and what they haven't seen yet.
 *
 * It exists so the room can address users without knowing how they're connected. The events wait
 * here until the event loop delivers them, at the end of the same round.
 */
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
