package io.github.dandidev.sshc.chat

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

/** The colors a user can pick, named by meaning, so that only whoever shows them knows how a screen draws them. */
public enum class NickColor(public val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    public companion object {
        /** Returns the color called [name] in any letter case, or null if there is none. */
        public fun namedOrNull(name: String): NickColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

/** How a user appears to others, immutable so that an event keeps the nick and color its sender had then. */
public data class Profile(val nick: String, val color: NickColor)

/**
 * Something that happened in the chat, from one user's point of view, with profiles as they were then.
 * Whoever shows it decides how it looks.
 */
public sealed interface ChatEvent {
    public data class Welcome(val profile: Profile) : ChatEvent
    public data class Joined(val profile: Profile, val fingerprint: String) : ChatEvent
    public data class Left(val profile: Profile, val fingerprint: String) : ChatEvent
    /** The message [text] in the room, from the sender who looked like [profile] then. */
    public data class Said(val profile: Profile, val text: String) : ChatEvent
    public data class NickChanged(val oldNick: String, val fingerprint: String, val profile: Profile) : ChatEvent
    public data class NickTaken(val nick: String) : ChatEvent

    /** The person asked for [nick], which isn't a nick as it is, so their nick stays. */
    public data class NickNotAllowed(val nick: String) : ChatEvent
    public data class ColorChanged(val color: NickColor) : ChatEvent
}
