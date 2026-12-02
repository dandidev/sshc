package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Presence

/**
 * The badge the [Reception] gives a person it lets in, which they carry for the whole visit: what they send goes to the
 * chat under their [presence], which no one else can give, and only what is for them comes back. Reactor thread only.
 */
internal class Badge(
    /** The name of the person's stay in the chat. */
    val presence: Presence,
    private val apply: (ChatCommand) -> Unit,
    private val takeTheirs: () -> List<ChatEvent>,
) {
    /** Sends the command that [command] makes of this badge's presence, such as `ChatCommand::LeaveChat`. */
    fun send(command: (Presence) -> ChatCommand) {
        apply(command(presence))
    }

    /** Returns what the chat has had for this person since it was last taken, oldest first. */
    fun takeAnswers(): List<ChatEvent> = takeTheirs()
}
