package io.github.dandidev.sshc.chat

// The chat's own vocabulary. Nothing in here knows about terminals or SSH.

/** Named by meaning, so that only whoever shows a color knows how a screen draws it. */
public enum class NickColor(public val label: String) {
    RED("red"), GREEN("green"), YELLOW("yellow"), BLUE("blue"),
    MAGENTA("magenta"), CYAN("cyan"), ORANGE("orange"), PINK("pink");

    internal companion object {
        /** [name] in any letter case. */
        fun namedOrNull(name: String): NickColor? = entries.firstOrNull { it.label == name.lowercase() }
    }
}

/** How a user appears to others; immutable, so an event keeps the nick and color its sender had then. */
public data class Profile(val nick: String, val color: NickColor)

/** What happened, from one user's point of view, with profiles as they were then; whoever shows it decides how it looks. */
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
