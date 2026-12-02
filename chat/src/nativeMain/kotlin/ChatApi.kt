package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.LocalChat

// The API of the module `chat`: the only file that declares anything public. Changes go in as [ChatCommand]s to a
// [Chat], answers come back as [CommandOutcome]s and what happened as [ChatEvent]s. Nothing in here knows about
// terminals or SSH.

/**
 * A chat: changes go in as [ChatCommand]s, what happened to the users comes out through [takeEvents], and whoever is
 * in it is named by a [Presence]. A deterministic state machine that never calls its user back; an interface,
 * so that something else can stand before it. Reactor thread only.
 */
public interface Chat {
    /**
     * Applies [command] and returns what became of it: an [Admission] for a join, a [Renaming] for a wish for another
     * nick, [CommandOutcome.ColorChanged] for a color, [CommandOutcome.Applied] for the rest. A command about someone
     * not in the chat, or a join that is refused, changes nothing.
     */
    public fun apply(command: ChatCommand): CommandOutcome

    /**
     * Returns the events not taken yet, by the presence they are to be shown to, each one's oldest first, and empties
     * them. Nothing is kept for someone who has left.
     */
    public fun takeEvents(): Map<Presence, List<ChatEvent>>

    /** Returns how the person in the chat as [presence] appears now, or null if they aren't in it. */
    public fun profileOrNull(presence: Presence): Profile?
}

/**
 * Returns a new, empty chat that applies each command at once. No nick in it starts with [reservedFirst], which its
 * user keeps for lines of its own.
 */
public fun Chat(reservedFirst: Char): Chat = LocalChat(reservedFirst)

/**
 * A person's stay in the chat, named by whoever sends the commands about it, so that what the chat has to say to them
 * reaches them and no one else with the same key. A type of its own, so that it can't be mistaken for anything else.
 */
public value class Presence(public val number: Long)

/**
 * The fingerprint of a user's key, [text], which names the user in the chat: one key is one person, and [short] is the
 * part to show next to a nick, cut by whoever made the fingerprint, who knows its format. A type of its own, so that
 * it can't be mistaken for a nick or any other text.
 */
public data class Fingerprint(val text: String, val short: String)

/**
 * One change of the chat's state, as data, so that every node can apply the same commands in the same order and
 * get the same state. Whatever is random or depends on time comes in the command; [Chat.apply] adds none.
 */
public sealed interface ChatCommand {
    /** The presence of the person the command is about. */
    public val presence: Presence

    /** A person with the key [fingerprint] asks to come in as [wantedNick] with the color [color]; see [Admission]. */
    public data class Join(
        override val presence: Presence,
        val fingerprint: Fingerprint,
        val wantedNick: String,
        val color: NickColor,
    ) : ChatCommand

    /** A message for the room. */
    public data class Say(override val presence: Presence, val text: String) : ChatCommand

    /** A wish to be called [wantedNick]. */
    public data class ChangeNick(override val presence: Presence, val wantedNick: String) : ChatCommand

    /** A wish for the color [color], which whoever asks has chosen already, as a random one comes in the command. */
    public data class ChangeColor(override val presence: Presence, val color: NickColor) : ChatCommand

    /** The person is gone from the chat: they quit, were thrown out or lost their connection. */
    public data class LeaveChat(override val presence: Presence) : ChatCommand
}

/**
 * What [Chat.apply] answers a command with, given at the moment it decides, so that whoever asked learns what became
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

    /** The wanted nick isn't a nick as it is, by the [rules]. */
    public data class NickNotAllowed(val rules: NickRules) : Admission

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

    /** The wanted nick isn't a nick as it is, by the [rules]. */
    public data class NickNotAllowed(override val oldNick: String, val rules: NickRules) : Renaming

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
 * What a refused person needs to know of the rule for names, besides that only visible characters count and that no
 * space may stand at either end: the most characters a nick may have, [maxLength], and the one it mustn't start with,
 * [reservedFirst].
 */
public data class NickRules(val maxLength: Int, val reservedFirst: Char)
