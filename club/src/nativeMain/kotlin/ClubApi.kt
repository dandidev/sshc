package io.github.dandidev.sshc.club

import io.github.dandidev.sshc.club.internal.CommandCodec
import io.github.dandidev.sshc.club.internal.LocalClub
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.text.Text

// The API of the module `club`: the only file that declares anything public. Changes go in as [ClubCommand]s to a
// [Club], and everything that comes of them, answers included, comes out as [ClubEvent]s, each for a [Presence].
// Nothing in here knows about terminals or SSH.

/**
 * A club: changes go in as [ClubCommand]s, what happened to the users comes out through [takeEvents], and whoever is
 * in it is named by a [Presence]. A deterministic state machine that never calls its user back; an interface,
 * so that something else can stand before it. Reactor thread only.
 */
public interface Club {
    /**
     * Applies [command]. Nothing comes back: what became of it, an answer to whoever asked included, comes out through
     * [takeEvents]. A command about someone not in the club, or a join that is refused, changes nothing.
     */
    public fun apply(command: ClubCommand)

    /**
     * Returns the events not taken yet, by the presence they are to be shown to, each one's oldest first, and empties
     * them. Nothing is kept for someone who has left.
     */
    public fun takeEvents(): Map<Presence, List<ClubEvent>>

    /**
     * Returns the club as it is now, without what waits to be taken, as bytes that [restoredOrNull] makes a club of
     * again, which goes on as this one would: its first byte is the version of the form.
     */
    public fun snapshot(): ByteArray

    public companion object {
        /**
         * Returns a club that applies each command at once, made from the [bytes] of a [snapshot], or null if they are
         * damaged: of another version, not all used, or holding a value that breaks its type's rule, as a nick that
         * starts with [reservedFirst].
         */
        public fun restoredOrNull(bytes: ByteArray, reservedFirst: Char): Club? = LocalClub.restoredOrNull(bytes, reservedFirst)
    }
}

/** Returns a new, empty club that applies each command at once. */
public fun Club(): Club = LocalClub()

/**
 * Returns [command] as bytes, in a form that [decodeCommandOrNull] reads back: its first byte is the version of the
 * form, so that a log of commands can tell what it holds.
 */
public fun encodeCommand(command: ClubCommand): ByteArray = CommandCodec.encode(command)

/**
 * Returns the command that [bytes] spell, or null if they are damaged: of an unknown version or kind, cut short, too
 * long, not UTF-8, a nick that isn't one (none starts with [reservedFirst]) or a color that isn't one. Whether the
 * command is right is not asked here.
 */
public fun decodeCommandOrNull(bytes: ByteArray, reservedFirst: Char): ClubCommand? = CommandCodec.decodeOrNull(bytes, reservedFirst)

/**
 * A person's stay in the club, named by whoever sends the commands about it, so that what the club has to say to them
 * reaches them and no one else with the same key. It is the sender's [number] for it, with [node], the number of the
 * machine in the cluster (0 when the program runs alone), and [run], a random number for this run of the program on
 * it: so that no two nodes, nor a node that has restarted, name two stays alike, and everyone who was on a machine, or
 * on one of its earlier runs, can be told from the presence.
 */
public data class Presence(public val node: NodeId, public val run: Long, public val number: Long)

/**
 * The fingerprint of a user's key, [text], which names the user in the club: one key is one person, and [short] is the
 * part to show next to a nick, cut by whoever made the fingerprint, who knows its format. A type of its own, so that
 * it can't be mistaken for a nick or any other text.
 */
public data class Fingerprint(val text: String, val short: String)

/**
 * One change of the club's state, as data, so that every node can apply the same commands in the same order and
 * get the same state. Whatever is random or depends on time comes in the command; [Club.apply] adds none.
 */
public sealed interface ClubCommand {
    /** A command about one person. */
    public sealed interface OfPerson : ClubCommand {
        /** The presence of the person the command is about. */
        public val presence: Presence
    }

    /**
     * The machine [node] has begun its run [run]: everyone who came in on an earlier run of it has lost their
     * connection with the old run, and leaves. Whoever came in on another machine, or on this run, stays.
     */
    public data class NodeRestarted(val node: NodeId, val run: Long) : ClubCommand

    /**
     * The machine [node] has been silent for so long that the cluster takes it for gone: everyone on it, on any run,
     * leaves, and each is told with [ClubEvent.Removed], so that the machine, if it still runs, lets them go too.
     */
    public data class NodeLost(val node: NodeId) : ClubCommand

    /** A person with the key [fingerprint] asks to come in as [wantedNick] with the color [color]; see [ClubEvent.Welcome] and [ClubEvent.JoinRefused]. */
    public data class Join(
        override val presence: Presence,
        val fingerprint: Fingerprint,
        val wantedNick: Nick,
        val color: NickColor,
    ) : OfPerson

    /** A message for the room. */
    public data class Say(override val presence: Presence, val text: String) : OfPerson

    /** A wish to be called [wantedNick]. */
    public data class ChangeNick(override val presence: Presence, val wantedNick: Nick) : OfPerson

    /** A wish for the color [color], which whoever asks has chosen already, as a random one comes in the command. */
    public data class ChangeColor(override val presence: Presence, val color: NickColor) : OfPerson

    /** The person is gone from the club: they quit, were thrown out or lost their connection. */
    public data class LeaveClub(override val presence: Presence) : OfPerson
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
public data class Profile(val nick: Nick, val color: NickColor)

/**
 * Something that happened in the club, from one presence's point of view, with profiles as they were then: an
 * [Answer] to a command of the person themselves, [News] of the room, or [Removed].
 */
public sealed interface ClubEvent {
    /** The answer to a command of the person it is for, and only to them. */
    public sealed interface Answer : ClubEvent

    /** What happened in the room, told to those in it. */
    public sealed interface News : ClubEvent

    /**
     * The person is no longer in the club, though they didn't ask to go: their machine was taken for gone. The last
     * event for that presence.
     */
    public data object Removed : ClubEvent

    /** The person is in the club as [profile]: the answer to their join. */
    public data class Welcome(val profile: Profile) : Answer

    /** The person is not let in, for the [refusal]: the answer to their join. */
    public data class JoinRefused(val refusal: JoinRefusal) : Answer

    /** The person's message is in the room: the answer to it, which tells them nothing they would see. */
    public data object MessageSaid : Answer

    /** The person, with the key [fingerprint], was called [oldNick], and is [profile] now: the answer to their wish. */
    public data class Renamed(val oldNick: Nick, val fingerprint: Fingerprint, val profile: Profile) : Answer

    /** The person keeps [oldNick] and is not given [wantedNick], for the [refusal]: the answer to their wish. */
    public data class NickRefused(val oldNick: Nick, val wantedNick: Nick, val refusal: NickRefusal) : Answer

    /** The person looks like [profile] now, with the color they asked for: the answer to their wish. */
    public data class ColorChanged(val profile: Profile) : Answer

    /** Someone with the key [fingerprint] came in as [profile]. */
    public data class Joined(val profile: Profile, val fingerprint: Fingerprint) : News

    /** Someone with the key [fingerprint], who looked like [profile], left. */
    public data class Left(val profile: Profile, val fingerprint: Fingerprint) : News

    /** The message [text] in the room, from the sender who looked like [profile] then. */
    public data class Said(val profile: Profile, val text: String) : News

    /** Someone else, with the key [fingerprint], was called [oldNick], and is [profile] now. */
    public data class NickChanged(val oldNick: Nick, val fingerprint: Fingerprint, val profile: Profile) : News
}

/** Why a person is not let in. */
public sealed interface JoinRefusal {
    /** The key is in the club already: one key is one person, who is in the club once. */
    public data object AlreadyIn : JoinRefusal

    /** Someone in the club has the nick [nick] that the name makes. */
    public data class NickTaken(val nick: Nick) : JoinRefusal
}

/** Why a person is not given the nick they wished for. */
public sealed interface NickRefusal {
    /** Someone else has the wanted nick. */
    public data object Taken : NickRefusal

    /** The wanted nick is the one the person has. */
    public data object Unchanged : NickRefusal
}

/**
 * A name that is a nick as it is: it shows whole, by the rule of [Text.isShown], so that two nicks can't look the same
 * and none can act on a terminal, and it holds no byte that wasn't UTF-8; it has 1 to [MAX_LENGTH] characters; it
 * neither starts nor ends with a space; and it doesn't start with the character its maker reserves. Nothing is tidied:
 * a name is a nick or it is none. Made only by [ofOrNull], so one that exists is allowed; whoever takes a name in
 * checks it, and the club is given only nicks. A value: two are equal when their text is, letter case included; two
 * that differ only in letter case are the same name ([isSameNameAs]), which only one person may have.
 */
public class Nick private constructor(private val text: Text) {
    /** Returns the nick as a string. */
    override fun toString(): String = text.toString()

    /** Whether [other] is the same name, whatever the letter case of either. */
    public fun isSameNameAs(other: Nick): Boolean = toString().equals(other.toString(), ignoreCase = true)

    override fun equals(other: Any?): Boolean = other is Nick && other.text == text

    override fun hashCode(): Int = text.hashCode()

    public companion object {
        /** The most characters a nick may have, an emoji counting as one. */
        public const val MAX_LENGTH: Int = 24

        /** Returns [text] as a nick, or null if it isn't one as it is; none starts with [reservedFirst]. */
        public fun ofOrNull(text: Text, reservedFirst: Char): Nick? {
            val string = text.toString()
            val isNick = string.isNotEmpty() && text.isShown && text.length <= MAX_LENGTH &&
                !string.first().isWhitespace() && !string.last().isWhitespace() && string.first() != reservedFirst
            return if (isNick) Nick(text) else null
        }
    }
}
