package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Chat
import io.github.dandidev.sshc.text.DisplayText.isVisible

// The API of the module `chat`: the only file that declares anything public. Changes go in as [ChatCommand]s through
// [ChatApi], answers come back as [CommandOutcome]s and what happened as [ChatEvent]s. Nothing in here knows about
// terminals or SSH.

private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8
private const val NOTICE_MARK = '*'
private const val REPLACEMENT_CHARACTER = '�' // what a byte that isn't UTF-8 became

/**
 * The one way into the module: changes go in as [ChatCommand]s, what happened to the users comes out through
 * [takeEvents], and a user is named by the fingerprint of their key. It never calls the program back. Reactor thread
 * only.
 */
public object ChatApi {
    internal var chat = Chat() // behind it, so that tests can put another one there

    /**
     * Applies [command] and returns what became of it: an [Admission] for a join, a [Renaming] for a wish for another
     * nick, [CommandOutcome.ColorChanged] for a color, [CommandOutcome.Applied] for the rest. A command about someone not in the chat, or a join that is refused,
     * changes nothing.
     */
    public fun apply(command: ChatCommand): CommandOutcome = chat.apply(command)

    /**
     * Returns the events not taken yet, by the fingerprint of the user they are to be shown to, each user's oldest
     * first, and empties them. Nothing is kept for someone who has left.
     */
    public fun takeEvents(): Map<Fingerprint, List<ChatEvent>> = chat.takeEvents()

    /** Returns how the user with the key [fingerprint] appears now, or null if they aren't in the chat. */
    public fun profileOrNull(fingerprint: Fingerprint): Profile? = chat.profileOrNull(fingerprint)
}

/**
 * The fingerprint of a user's key, "SHA256:...", which names the user in the chat: one key is one person. A type of its
 * own, so that it can't be mistaken for a nick or any other text.
 */
public value class Fingerprint(public val text: String)

/**
 * One change of the chat's state, as data, so that every node can apply the same commands in the same order and
 * get the same state. Whatever is random or depends on time comes in the command; [ChatApi.apply] adds none.
 */
public sealed interface ChatCommand {
    /** The fingerprint of the key of the user the command is about. */
    public val fingerprint: Fingerprint

    /** A person asks to come in as [wantedNick] with the color [color]; see [Admission]. */
    public data class Join(
        override val fingerprint: Fingerprint,
        val wantedNick: String,
        val color: NickColor,
    ) : ChatCommand

    /** A message for the room. */
    public data class Say(override val fingerprint: Fingerprint, val text: String) : ChatCommand

    /** A wish to be called [wantedNick]. */
    public data class ChangeNick(override val fingerprint: Fingerprint, val wantedNick: String) : ChatCommand

    /** A wish for the color [color], which whoever asks has chosen already, as a random one comes in the command. */
    public data class ChangeColor(override val fingerprint: Fingerprint, val color: NickColor) : ChatCommand

    /** The person is gone from the chat: they quit, were thrown out or lost their connection. */
    public data class LeaveChat(override val fingerprint: Fingerprint) : ChatCommand
}

/**
 * What [ChatApi.apply] answers a command with, given at the moment it decides, so that whoever asked learns what became
 * of the command without reading anyone's events.
 */
public sealed interface CommandOutcome {
    /** The command was carried out, and there is nothing more to tell of it. */
    public data object Applied : CommandOutcome

    /** The command is about someone who isn't in the chat, so it changed nothing. */
    public data object NotInChat : CommandOutcome

    /** The person's color is [color] now. */
    public data class ColorChanged(val color: NickColor) : CommandOutcome
}

/** What the chat made of a person who asked to come in: they are admitted, or refused for one of three reasons. */
public sealed interface Admission : CommandOutcome {
    /** The person is in the chat, as [nick]: their name as it is. */
    public data class Admitted(val nick: String) : Admission

    /** The wanted nick isn't a nick as it is, by the rule of [NickPolicy]. */
    public data object NickNotAllowed : Admission

    /** The key is in the chat already: one key is one person, who is in the chat once. */
    public data object AlreadyIn : Admission

    /** Someone in the chat has the nick [nick] that the name makes. */
    public data class NickTaken(val nick: String) : Admission
}

/** What the chat made of a wish for another nick: the nick changed, or it stays for one of three reasons. */
public sealed interface Renaming : CommandOutcome {
    /** The nick the person had when the chat decided. */
    public val oldNick: String

    /** The person is called [newNick] now. */
    public data class Renamed(override val oldNick: String, val newNick: String) : Renaming

    /** Someone else has the wanted nick. */
    public data class NickTaken(override val oldNick: String) : Renaming

    /** The wanted nick isn't a nick as it is, by the rule of [NickPolicy]. */
    public data class NickNotAllowed(override val oldNick: String) : Renaming

    /** The wanted nick is the one the person has. */
    public data class Unchanged(override val oldNick: String) : Renaming
}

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
 * Whoever shows it decides how it looks. What became of a person's own command is not one: its [CommandOutcome] tells.
 */
public sealed interface ChatEvent {
    public data class Welcome(val profile: Profile) : ChatEvent
    public data class Joined(val profile: Profile, val fingerprint: Fingerprint) : ChatEvent
    public data class Left(val profile: Profile, val fingerprint: Fingerprint) : ChatEvent
    /** The message [text] in the room, from the sender who looked like [profile] then. */
    public data class Said(val profile: Profile, val text: String) : ChatEvent
    public data class NickChanged(val oldNick: String, val fingerprint: Fingerprint, val profile: Profile) : ChatEvent
}

/**
 * The chat's one rule for names, at login and at each `/nick` alike: a name is a nick as it is, or it is refused;
 * nothing is tidied.
 */
public object NickPolicy {
    /** The most characters a nick may have, each code point counted once, so that an emoji is one. */
    public const val MAX_NICK_LENGTH: Int = 24

    /**
     * Whether [nick] may be a nick as it is: it shows whole, by the rule of `DisplayText`, so that two nicks can't
     * look the same and none can act on a terminal; it holds no byte that wasn't UTF-8; it has 1 to [MAX_NICK_LENGTH]
     * characters; it neither starts nor ends with a space; and it doesn't start with `*`, which would pass for a
     * server notice.
     */
    public fun isAllowed(nick: String): Boolean =
        nick.isNotEmpty() && isVisible(nick) && REPLACEMENT_CHARACTER !in nick &&
            codePointCount(nick) <= MAX_NICK_LENGTH &&
            !nick.first().isWhitespace() && !nick.last().isWhitespace() && nick.first() != NOTICE_MARK

    /** Returns the part of [fingerprint] that's short enough to show next to a name. */
    public fun shortFingerprint(fingerprint: Fingerprint): String =
        fingerprint.text.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)
}

// A visible text has whole surrogate pairs only, so each low surrogate ends one character above U+FFFF.
private fun codePointCount(text: String): Int = text.length - text.count { it.isLowSurrogate() }
