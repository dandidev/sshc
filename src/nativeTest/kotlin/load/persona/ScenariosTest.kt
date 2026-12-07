package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.LoadConfig
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class ScenariosTest {
    private val config = LoadConfig(
        users = 20, duration = 200.seconds, joinWindow = 10.seconds, settleBefore = 30.seconds, stay = 60.seconds, away = 40.seconds,
    )

    @Test
    fun `the scenarios a run can be asked for are the chat the waves and the crowd`() {
        assertEquals(setOf("chat", "waves", "crowd"), SCENARIOS.keys)
    }

    @Test
    fun `each scenario in the table is named as its entry`() {
        for ((name, make) in SCENARIOS) assertEquals(name, make(config, Random(1)).name)
    }

    @Test
    fun `the default scenario is in the table and a name that is not has no entry`() {
        assertEquals(true, DEFAULT_SCENARIO in SCENARIOS)
        assertNull(SCENARIOS["no-such-scenario"])
    }
}
