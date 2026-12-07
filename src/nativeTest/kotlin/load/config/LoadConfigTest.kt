package io.github.dandidev.sshc.load.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LoadConfigTest {
    @Test
    fun `a bot waits between its messages a quarter longer than the server's limit needs`() {
        assertEquals(1250.milliseconds, MIN_WRITE_INTERVAL)
    }

    @Test
    fun `impossible values are rejected`() {
        assertFailsWith<IllegalArgumentException> { LoadConfig(users = 1) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(users = MAX_BOTS + 1) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(duration = 2.minutes, joinWindow = 2.minutes) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(duration = 2.minutes, joinWindow = 1.minutes, leaveWindow = 61.seconds) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(minGap = 5.seconds, maxGap = 1.seconds) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(settleBefore = (-1).seconds) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(settleAfter = (-1).seconds) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(stay = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(away = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(abrupt = 1.1) }
    }

    @Test
    fun `the most present is 150 unless said and must be at least one`() {
        assertEquals(150, LoadConfig().maxPresent)
        assertEquals(40, LoadConfig(maxPresent = 40).maxPresent)
        assertFailsWith<IllegalArgumentException> { LoadConfig(maxPresent = 0) }
    }
}
