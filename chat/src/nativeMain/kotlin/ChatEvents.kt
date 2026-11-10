package io.github.dandidev.sshc.chat

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

/**
 * The colors a member can pick for their name.
 *
 * It names them by meaning, so that only whoever shows them has to know how a screen draws a color.
 */
public enum class NickColor(public val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    internal companion object {
        /** The color called [name] in any letter case, or null if there is none. */
        fun namedOrNull(name: String): NickColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

/**
 * How a member appears to others at a given moment.
 *
 * It's immutable, so an event can keep the name and color its sender had when it happened.
 */
public data class Profile(val nick: String, val color: NickColor)

/**
 * What happened in the chat, from one member's point of view.
 *
 * It keeps the chat free of terminal text: the chat decides what happened, whoever shows it how it looks.
 * Each event carries the profile as it was at that moment, so later changes can't alter a past event.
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
}
