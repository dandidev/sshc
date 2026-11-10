package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.NickColor
import io.github.dandidev.sshc.chat.internal.Profile
import io.github.dandidev.sshc.chat.internal.Room

/**
 * The chat: its room, and the way into it.
 *
 * It exists so that whoever runs the chat gets one [User] per person and never touches the room: who is in
 * it, and how names and events work, stay behind this. It's also where more rooms would go.
 */
public class Chat {
    private val room = Room()

    /**
     * Lets in the person who logged in as [username] with the key [fingerprint], over [connection], and
     * returns them as a user. Their nick is the name, tidied, and they get a color of their own. A name that
     * holds what a terminal could act on is refused: the user is told, never enters the room, and has left
     * at once, with [LeaveReason.INVALID_NAME]. [tryTakeMessage] says whether one more of their messages may
     * go out; [onEvents] runs when events start waiting for a user, which [User.deliver] then shows.
     */
    public fun join(
        username: String,
        fingerprint: String,
        connection: Connection,
        tryTakeMessage: () -> Boolean,
        onEvents: (User) -> Unit,
    ): User {
        val profile = Profile(cleanNick(username, fingerprint), NickColor.entries.random())
        val user = User(fingerprint, profile, room, connection, tryTakeMessage, onEvents)
        if (isValidName(username)) user.join() else user.refuseName()
        return user
    }
}
