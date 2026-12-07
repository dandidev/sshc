package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ServerFitTest {
    @Test
    fun `the server gets room for five people besides the bots`() {
        assertEquals(25, ServerFit.connectionLimitOf(LoadConfig()))
        assertEquals(20 + 5 + 5, ServerFit.connectionLimitOf(LoadConfig(stay = 60.seconds)), "a quarter more when the bots come and go")
    }

    @Test
    fun `a tempo that would push a talker over the server's limit is rejected`() {
        ServerFit.checkMessageRate(LoadConfig(users = 20, minGap = 200.milliseconds, maxGap = 200.milliseconds))
        assertFailsWith<IllegalArgumentException> { ServerFit.checkMessageRate(LoadConfig(users = 20, minGap = 100.milliseconds, maxGap = 100.milliseconds)) }
    }

    @Test
    fun `the only talker of two users says all the room's messages and is checked so`() {
        // 1.4 messages a second in the room: 0.86 a second for a talker who said six in ten, but all of them for this one.
        assertFailsWith<IllegalArgumentException> { ServerFit.checkMessageRate(LoadConfig(users = 2, minGap = 700.milliseconds, maxGap = 700.milliseconds)) }
    }
}
