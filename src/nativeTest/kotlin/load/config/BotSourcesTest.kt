package io.github.dandidev.sshc.load.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BotSourcesTest {
    @Test
    fun `the bots leave 127_0_0_1 free and no address gets more than its share of bots`() {
        val botsPerSource = (0 until MAX_BOTS).groupingBy(::botSourceOf).eachCount()
        assertTrue("127.0.0.1" !in botsPerSource)
        assertEquals("127.0.0.2", botSourceOf(0))
        assertEquals("127.0.0.254", botSourceOf(MAX_BOTS - 1))
        assertTrue(botsPerSource.values.all { it <= BOTS_PER_SOURCE })
    }
}
