package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.NickColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The log of a server running alone. */
class CommandLogTest {
    @Test
    fun `the local log returns what the chat made of a command`() {
        val outcome = LocalCommandLog(Chat(onEvents = {})).propose(ChatCommand.LeaveChat("SHA256:ghost"))
        assertEquals(CommandOutcome.NotInChat, outcome)
    }

    @Test
    fun `the local log applies a command at once`() {
        val chat = Chat(onEvents = {})
        LocalCommandLog(chat).propose(ChatCommand.Join("SHA256:alice", "alice", NickColor.RED))
        assertNotNull(chat.userOrNull("SHA256:alice"))
    }
}
