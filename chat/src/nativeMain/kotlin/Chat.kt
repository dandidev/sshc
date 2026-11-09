package io.github.dandidev.sshc.chat

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

/**
 * The colors a user can pick for their name.
 *
 * It names them by meaning, so that only the rendering has to know how a terminal shows a color.
 */
internal enum class ChatColor(val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    companion object {
        /** The color called [name] in any letter case, or null if there is none. */
        fun namedOrNull(name: String): ChatColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

/**
 * How a user appears to others at a given moment.
 *
 * It's immutable, so an event can keep the name and color its sender had when it happened.
 */
internal data class Profile(val nick: String, val color: ChatColor)

/**
 * What happened in the chat, from one user's point of view.
 *
 * It keeps the chat logic free of terminal text: [Room] decides what happened, `render` how it looks.
 * Each event carries the profile as it was at that moment, so later changes can't alter a past event.
 */
internal sealed interface ChatEvent {
    data class Welcome(val user: Profile) : ChatEvent
    data class Joined(val user: Profile, val fingerprint: String) : ChatEvent
    data class Left(val user: Profile, val fingerprint: String) : ChatEvent
    data class Said(val user: Profile, val text: String) : ChatEvent
    data class Renamed(val oldNick: String, val fingerprint: String, val user: Profile) : ChatEvent
    data class NickTaken(val nick: String) : ChatEvent
    data class UnknownColor(val known: List<String>) : ChatEvent
    data class ColorSet(val name: String) : ChatEvent
}

/**
 * One participant of the chat: who they are, and what they haven't seen yet.
 *
 * It exists so the room can address users without knowing how they're connected. The events wait in
 * a [Inbox], which runs [onEvents] when the first one arrives, until the event loop delivers them.
 */
internal class ChatUser(val fingerprint: String, var profile: Profile, onEvents: () -> Unit = {}) {
    private val events = Inbox<ChatEvent>(onEvents)

    /** Queues [event] until the user is shown it. */
    fun post(event: ChatEvent) {
        events.tryPut(event)
    }

    /** Returns the queued events, oldest first, and empties the queue. */
    fun takeAll(): List<ChatEvent> = events.takeAll()
}
