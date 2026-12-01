package io.github.dandidev.sshc.commandlog

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.CommandOutcome

/**
 * The ordered log of the chat's commands: a node proposes a command, and the log applies the commands to the
 * chat in one order. It is the border that Raft will sit behind, so that the chat never knows how many nodes
 * there are.
 */
internal interface CommandLog {
    /**
     * Proposes [command]; it is applied once the log has it in its order, which may be later. Returns what became of
     * it; with a log that applies at once the answer is there to return.
     */
    fun propose(command: ChatCommand): CommandOutcome
}

/** The log of a server running alone: it applies every command to the chat at once. */
internal class LocalCommandLog : CommandLog {
    override fun propose(command: ChatCommand): CommandOutcome = ChatApi.apply(command)
}
