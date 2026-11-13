package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.NickColor
import kotlin.test.Test
import kotlin.test.assertNotNull

/** The log of a server running alone. */
class CommandLogTest {
    @Test
    fun `the local log applies a command at once`() {
        val chat = Chat(onEvents = {})
        LocalCommandLog(chat).propose(ChatCommand.Join("SHA256:alice", "alice", "alice#1", NickColor.RED))
        assertNotNull(chat.userOrNull("SHA256:alice"))
    }
}
