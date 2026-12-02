package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.LocalChat
import io.github.dandidev.sshc.text.Text

// The API of the module `chat`: the only file that declares anything public. Changes go in as [ChatCommand]s to a
// [Chat], and everything that comes of them, answers included, comes out as [ChatEvent]s, each for a [Presence].
// Nothing in here knows about terminals or SSH.

/**
 * A chat: changes go in as [ChatCommand]s, what happened to the users comes out through [takeEvents], and whoever is
 * in it is named by a [Presence]. A deterministic state machine that never calls its user back; an interface,
 * so that something else can stand before it. Reactor thread only.
 */
public interface Chat {
    /**
     * Applies [command]. Nothing comes back: what became of it, an answer to whoever asked included, comes out through
     * [takeEvents]. A command about someone not in the chat, or a join that is refused, changes nothing.
     */
    public fun apply(command: ChatCommand)

    /**
     * Returns the events not taken yet, by the presence they are to be shown to, each one's oldest first, and empties
     * them. Nothing is kept for someone who has left.
     */
    public fun takeEvents(): Map<Presence, List<ChatEvent>>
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

    /** A person with the key [fingerprint] asks to come in as [wantedNick] with the color [color]; see [ChatEvent.Welcome] and [ChatEvent.JoinRefused]. */
    public data class Join(
        override val presence: Presence,
        val fingerprint: Fingerprint,
        val wantedNick: Text,
        val color: NickColor,
    ) : ChatCommand

    /** A message for the room. */
    public data class Say(override val presence: Presence, val text: String) : ChatCommand

    /** A wish to be called [wantedNick]. */
    public data class ChangeNick(override val presence: Presence, val wantedNick: Text) : ChatCommand

    /** A wish for the color [color], which whoever asks has chosen already, as a random one comes in the command. */
    public data class ChangeColor(override val presence: Presence, val color: NickColor) : ChatCommand

    /** The person is gone from the chat: they quit, were thrown out or lost their connection. */
    public data class LeaveChat(override val presence: Presence) : ChatCommand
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
 * Something that happened in the chat, from one presence's point of view, with profiles as they were then. Some are
 * what happens in the room, and some are the answer to a command of the person themselves.
 */
public sealed interface ChatEvent {
    /** The person is in the chat as [profile]: the answer to their join. */
    public data class Welcome(val profile: Profile) : ChatEvent

    /** The person is not let in, for the [refusal]: the answer to their join. */
    public data class JoinRefused(val refusal: JoinRefusal) : ChatEvent

    /** Someone with the key [fingerprint] came in as [profile]. */
    public data class Joined(val profile: Profile, val fingerprint: Fingerprint) : ChatEvent

    /** Someone with the key [fingerprint], who looked like [profile], left. */
    public data class Left(val profile: Profile, val fingerprint: Fingerprint) : ChatEvent

    /** The message [text] in the room, from the sender who looked like [profile] then. */
    public data class Said(val profile: Profile, val text: String) : ChatEvent

    /** Whoever had the key [fingerprint] was called [oldNick], and is [profile] now. */
    public data class NickChanged(val oldNick: String, val fingerprint: Fingerprint, val profile: Profile) : ChatEvent

    /** The person keeps [oldNick] and is not given [wantedNick], for the [refusal]: the answer to their wish. */
    public data class NickRefused(val oldNick: String, val wantedNick: String, val refusal: NickRefusal) : ChatEvent

    /** The person looks like [profile] now, with the color they asked for: the answer to their wish. */
    public data class ColorChanged(val profile: Profile) : ChatEvent
}

/** Why a person is not let in. */
public sealed interface JoinRefusal {
    /** The wanted nick isn't a nick as it is, by the [rules]. */
    public data class NickNotAllowed(val rules: NickRules) : JoinRefusal

    /** The key is in the chat already: one key is one person, who is in the chat once. */
    public data object AlreadyIn : JoinRefusal

    /** Someone in the chat has the nick [nick] that the name makes. */
    public data class NickTaken(val nick: String) : JoinRefusal
}

/** Why a person is not given the nick they wished for. */
public sealed interface NickRefusal {
    /** The wanted nick isn't a nick as it is, by the [rules]. */
    public data class NotAllowed(val rules: NickRules) : NickRefusal

    /** Someone else has the wanted nick. */
    public data object Taken : NickRefusal

    /** The wanted nick is the one the person has. */
    public data object Unchanged : NickRefusal
}

/**
 * What a refused person needs to know of the rule for names, besides that only visible characters count and that no
 * space may stand at either end: the most characters a nick may have, [maxLength], and the one it mustn't start with,
 * [reservedFirst].
 */
public data class NickRules(val maxLength: Int, val reservedFirst: Char)
