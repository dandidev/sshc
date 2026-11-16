package io.github.dandidev.sshc.chat

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

/** The colors a user can pick, named by meaning, so that only whoever shows them knows how a screen draws them. */
public enum class NickColor(public val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    internal companion object {
        /** Returns the color called [name] in any letter case, or null if there is none. */
        fun namedOrNull(name: String): NickColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

/** How a user appears to others, immutable so that an event keeps the nick and color its sender had then. */
public data class Profile(val nick: String, val color: NickColor)

/**
 * Something that happened in the chat, from one user's point of view, with profiles as they were then.
 * Whoever shows it decides how it looks.
 */
public sealed interface ChatEvent {
    public data class Welcome(val user: Profile) : ChatEvent
    public data class Joined(val user: Profile, val fingerprint: String) : ChatEvent
    public data class Left(val user: Profile, val fingerprint: String) : ChatEvent
    public data class Said(val user: Profile, val text: String) : ChatEvent
    public data class Renamed(val oldNick: String, val fingerprint: String, val user: Profile) : ChatEvent
    public data class NickTaken(val nick: String) : ChatEvent
    public data class UnknownColor(val known: List<String>) : ChatEvent
    public data class ColorSet(val name: String) : ChatEvent

    /** A private message came from [user]; its text shows only in the room of the two. */
    public data class PrivateNotice(val user: Profile, val fingerprint: String) : ChatEvent

    /** The user is in [room] now; the room's last messages follow. */
    public data class WentTo(val room: CurrentRoom) : ChatEvent

    /** There is no private room with the user called [nick]. */
    public data class NoConversation(val nick: String) : ChatEvent

    /** Nobody called [nick] is logged in. */
    public data class NotHere(val nick: String) : ChatEvent

    /** A private message to its own sender, which no room holds. */
    public data object NotToYourself : ChatEvent
}
