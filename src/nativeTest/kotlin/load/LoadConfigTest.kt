package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LoadConfigTest {
    @Test
    fun `twenty users are three talkers and twelve occasional users and five readers`() {
        val config = LoadConfig()
        assertEquals(listOf(3, 12, 5), listOf(config.talkers, config.occasionals, config.readers))
        assertEquals(List(3) { Role.TALKER } + List(12) { Role.OCCASIONAL } + List(5) { Role.READER }, (0 until 20).map(config::roleOf))
    }

    @Test
    fun `a bot waits between its messages a quarter longer than the server's limit needs`() {
        assertEquals(1250.milliseconds, MIN_WRITE_INTERVAL)
    }

    @Test
    fun `the bots leave 127_0_0_1 free and no address gets more than its share of bots`() {
        val config = LoadConfig(users = LoadConfig.MAX_USERS)
        val botsPerSource = (0 until config.users).groupingBy(config::sourceOf).eachCount()
        assertTrue("127.0.0.1" !in botsPerSource)
        assertEquals("127.0.0.2", config.sourceOf(0))
        assertEquals("127.0.0.254", config.sourceOf(config.users - 1))
        assertTrue(botsPerSource.values.all { it <= LoadConfig.BOTS_PER_SOURCE })
    }

    @Test
    fun `the server gets room for five people besides the bots`() {
        assertEquals(25, LoadConfig().maxConnections)
        assertEquals(20 + 5 + 5, LoadConfig(stay = 60.seconds).maxConnections, "a quarter more when the bots come and go")
    }

    @Test
    fun `a pause of one to five seconds is one message every three seconds`() {
        assertEquals(1 / 3.0, LoadConfig().messagesPerSecond)
    }

    @Test
    fun `a tempo that would push a talker over the server's limit is rejected`() {
        LoadConfig(users = 20, minGap = 200.milliseconds, maxGap = 200.milliseconds)
        assertFailsWith<IllegalArgumentException> { LoadConfig(users = 20, minGap = 100.milliseconds, maxGap = 100.milliseconds) }
    }

    @Test
    fun `impossible values are rejected`() {
        assertFailsWith<IllegalArgumentException> { LoadConfig(users = 1) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(users = LoadConfig.MAX_USERS + 1) }
        assertFailsWith<IllegalArgumentException> { LoadConfig(duration = 2.minutes, joinWindow = 2.minutes) }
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
