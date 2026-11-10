package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.chat.internal.NickColor
import io.github.dandidev.sshc.chat.internal.ChatUser
import io.github.dandidev.sshc.chat.internal.Profile
import io.github.dandidev.sshc.chat.internal.Room

/**
 * The chat: its room, and the way into it.
 *
 * It exists so that whoever runs the chat gets one [ChatSession] per user and never touches the room:
 * who is in it, and how nicks and events work, stay behind this. It's also where more rooms would go.
 */
public class Chat {
    private val room = Room()

    /**
     * A session for the user with [fingerprint] and the wanted [nick], with a color of their own. The user
     * enters the room only with [ChatSession.join], so the caller can first set up what [onEvents] needs.
     * The session's output goes to [enqueueOutput]; [onEvents] runs when events start waiting for the user,
     * to be shown with [ChatSession.deliver]; and [tryTakeMessage] says whether one more message may go out.
     */
    public fun newSession(
        fingerprint: String,
        nick: String,
        enqueueOutput: (String) -> Unit,
        onEvents: () -> Unit,
        tryTakeMessage: () -> Boolean,
    ): ChatSession {
        val user = ChatUser(fingerprint, Profile(nick, NickColor.entries.random()), onEvents)
        return ChatSession(user, room, enqueueOutput, tryTakeMessage)
    }
}
