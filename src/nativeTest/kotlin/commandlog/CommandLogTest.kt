package io.github.dandidev.sshc.commandlog

import io.github.dandidev.sshc.chat.ChatApi
import io.github.dandidev.sshc.chat.ChatCommand
import io.github.dandidev.sshc.chat.CommandOutcome
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.freshChat
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private val FINGERPRINT = Fingerprint("SHA256:commandlog")

/** The log of a server running alone. */
class CommandLogTest {
    // The chat lives as long as the process, so each test starts with a new one.
    @BeforeTest
    fun emptyTheChat() = freshChat()

    @Test
    fun `the local log returns what the chat made of a command`() {
        val outcome = LocalCommandLog().propose(ChatCommand.LeaveChat(Fingerprint("SHA256:ghost")))
        assertEquals(CommandOutcome.NotInChat, outcome)
    }

    @Test
    fun `the local log applies a command at once`() {
        LocalCommandLog().propose(ChatCommand.Join(FINGERPRINT, "commandlog", NickColor.RED))
        assertNotNull(ChatApi.profileOrNull(FINGERPRINT))
    }
}
