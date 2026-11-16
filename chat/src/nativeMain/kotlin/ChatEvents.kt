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
    /**
     * [user] said [text]. In a private room [partner] is the other person as the one it is shown to sees them, and
     * the line is shown with it as a prefix; in `#main` it is null.
     */
    public data class Said(val user: Profile, val text: String, val partner: Profile? = null) : ChatEvent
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

    /** [user] left the private room they shared with the person this is shown to. */
    public data class ConversationLeft(val user: Profile) : ChatEvent

    /** The person this is shown to left the private room they shared with [other]. */
    public data class YouLeftConversation(val other: Profile) : ChatEvent

    /** [user] deleted the private room they shared with the person this is shown to. */
    public data class ConversationDeleted(val user: Profile) : ChatEvent

    /** The person this is shown to deleted the private room they shared with [other]. */
    public data class YouDeletedConversation(val other: Profile) : ChatEvent

    /** The rooms the person this is shown to belongs to: `#main`, current if [isMainCurrent], and their [conversations]. */
    public data class Rooms(val isMainCurrent: Boolean, val conversations: List<Conversation>) : ChatEvent

    /** The person this is shown to belongs to as many private rooms as they may, so a new one is refused. */
    public data object TooManyConversations : ChatEvent

    /** [user] left the chat, so the private room they shared with the person this is shown to is closed. */
    public data class ConversationClosed(val user: Profile) : ChatEvent

    /** Nobody called [nick] is logged in. */
    public data class NotHere(val nick: String) : ChatEvent

    /** A private message to its own sender, which no room holds. */
    public data object NotToYourself : ChatEvent
}
