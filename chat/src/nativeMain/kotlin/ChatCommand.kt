package io.github.dandidev.sshc.chat

/**
 * One change of the chat's state, as data, so that every node can apply the same commands in the same order and
 * get the same state. Whatever is random or depends on time comes in the command; [Chat.apply] adds none.
 */
public sealed interface ChatCommand {
    /** The fingerprint of the key of the user the command is about. */
    public val fingerprint: String

    /**
     * A person logged in as [username]; [joinId] names this join, so that only its own [LeaveChat] counts, and [color]
     * is used if they are new.
     */
    public data class Join(
        override val fingerprint: String,
        val username: String,
        val joinId: String,
        val color: NickColor,
    ) : ChatCommand

    /** A message for the room. */
    public data class Say(override val fingerprint: String, val text: String) : ChatCommand

    /** A private message for the user called [nick], in their room of two. */
    public data class SayTo(override val fingerprint: String, val nick: String, val text: String) : ChatCommand

    /** A wish to be in `#main`. */
    public data class GoToMain(override val fingerprint: String) : ChatCommand

    /** A wish to be in the private room with the user called [nick]. */
    public data class GoToPrivate(override val fingerprint: String, val nick: String) : ChatCommand

    /** A wish to leave the private room with the user called [nick], which stays for the other. */
    public data class LeaveRoom(override val fingerprint: String, val nick: String) : ChatCommand

    /** A wish to delete the private room with the user called [nick], for both. */
    public data class DeleteRoom(override val fingerprint: String, val nick: String) : ChatCommand

    /** A wish to see the rooms the user belongs to. */
    public data class ListRooms(override val fingerprint: String) : ChatCommand

    /** A wish to be called [wanted]. */
    public data class ChangeNick(override val fingerprint: String, val wanted: String) : ChatCommand

    /** A wish for the color called [name]; [randomColor] is used when [name] asks for a random one. */
    public data class ChangeColor(
        override val fingerprint: String,
        val name: String,
        val randomColor: NickColor,
    ) : ChatCommand

    /** The end of the join named [joinId]; a later join of the same person isn't affected. */
    public data class LeaveChat(override val fingerprint: String, val joinId: String) : ChatCommand
}
