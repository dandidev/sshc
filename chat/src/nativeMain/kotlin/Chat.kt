package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.Room

private const val RANDOM_COLOR = "random"

/** What became of someone who asked to join the chat. */
public sealed interface JoinResult {
    /** They're in, as [member]. */
    public data class Joined(val member: Member) : JoinResult

    /** Their name holds what a terminal could act on: they're not let in. */
    public data object NameRefused : JoinResult
}

/**
 * The chat: its members, its room, and the rules for the whole chat.
 *
 * It exists so that whoever runs the chat lets people in, passes on what they ask for, and lets them go,
 * without knowing the room or the rules. A name and a color belong to a member for the whole chat, so they
 * are decided here: whether a name is allowed, whether a nick is free, which colors exist. [onEvents] runs
 * when events start waiting for a member, which [Member.takeEvents] then gives; [pickColor] gives each newcomer
 * a color. Reactor thread only.
 */
public class Chat(
    private val onEvents: (Member) -> Unit,
    private val pickColor: () -> NickColor = { NickColor.entries.random() },
) {
    private val room = Room()
    private val members = mutableSetOf<Member>()

    /**
     * Lets in the person who logged in as [username] with the key [fingerprint]. Their nick is the name,
     * tidied and made unique in the chat, and they get a color of their own. They are welcomed, and the
     * room hears that they joined.
     */
    public fun join(fingerprint: String, username: String): JoinResult {
        if (!NickPolicy.isValidName(username)) return JoinResult.NameRefused
        val nick = NickPolicy.uniqueNick(NickPolicy.cleanNick(username, fingerprint), ::isTaken)
        val member = Member(fingerprint, Profile(nick, pickColor()), onEvents)
        members += member
        member.post(ChatEvent.Welcome(member.profile))
        room.add(member)
        return JoinResult.Joined(member)
    }

    /** Passes [text] from [member] to the room. */
    public fun say(member: Member, text: String) {
        room.say(member, text)
    }

    /** Renames [member] to a cleaned-up [wanted], unless someone else in the chat has that name. */
    public fun changeNick(member: Member, wanted: String) {
        val old = member.profile.nick
        val clean = NickPolicy.cleanNick(wanted, member.fingerprint)
        when {
            clean == old -> {} // no change
            isTaken(clean, ignoring = member) -> member.post(ChatEvent.NickTaken(clean))
            else -> {
                member.profile = member.profile.copy(nick = clean)
                room.announce(ChatEvent.Renamed(old, member.fingerprint, member.profile))
            }
        }
    }

    /** Sets the color of [member] to the one called [name], or to a random one if [name] says so. */
    public fun changeColor(member: Member, name: String) {
        val color = if (name.equals(RANDOM_COLOR, ignoreCase = true)) NickColor.entries.random() else NickColor.namedOrNull(name)
        if (color == null) {
            member.post(ChatEvent.UnknownColor(NickColor.entries.map { it.label }))
        } else {
            member.profile = member.profile.copy(color = color)
            member.post(ChatEvent.ColorSet(name))
        }
    }

    /** Lets [member] go: the room hears that they left. Calling it again does nothing. */
    public fun leave(member: Member) {
        if (members.remove(member)) room.remove(member)
    }

    private fun isTaken(nick: String) = isTaken(nick, ignoring = null)

    private fun isTaken(nick: String, ignoring: Member?) =
        members.any { it !== ignoring && it.profile.nick.equals(nick, ignoreCase = true) }
}
