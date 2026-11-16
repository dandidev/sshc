package io.github.dandidev.sshc.chat

/** The room a user is in now: where their lines go, and the one whose messages they get as they are said. */
public sealed interface CurrentRoom {
    /** The name of the room. */
    public val id: RoomId

    /** `#main`, where everyone starts. */
    public data object Main : CurrentRoom {
        override val id: RoomId = RoomId.Main
    }

    /** The private room [room] with the user whose profile is [other], as they appear now. */
    public data class Private(val room: RoomId.Private, val other: Profile) : CurrentRoom {
        override val id: RoomId get() = room
    }
}
