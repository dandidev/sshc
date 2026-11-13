package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand

/**
 * The ordered log of the chat's commands: a node proposes a command, and the log applies the commands to the
 * chat in one order. It is the border that Raft will sit behind, so that the chat never knows how many nodes
 * there are.
 */
internal interface CommandLog {
    /** Proposes [command]; it is applied once the log has it in its order, which may be later. */
    fun propose(command: ChatCommand)
}

/** The log of a server running alone: it applies every command to [chat] at once. */
internal class LocalCommandLog(private val chat: Chat) : CommandLog {
    override fun propose(command: ChatCommand) = chat.apply(command)
}
