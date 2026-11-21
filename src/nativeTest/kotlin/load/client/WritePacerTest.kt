package io.github.dandidev.sshc.load.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WritePacerTest {
    private val pacer = WritePacer(interval = 1250.milliseconds)

    @Test
    fun `the first write is allowed at once`() {
        assertTrue(pacer.mayWriteAt(Duration.ZERO))
        assertEquals(Duration.ZERO, pacer.nextWriteAt())
    }

    @Test
    fun `the next write has to wait for the interval after the last`() {
        pacer.wrote(10.seconds)
        assertFalse(pacer.mayWriteAt(10.seconds + 1249.milliseconds))
        assertTrue(pacer.mayWriteAt(10.seconds + 1250.milliseconds))
        assertEquals(10.seconds + 1250.milliseconds, pacer.nextWriteAt())
    }

    @Test
    fun `an interval counts from the latest write`() {
        pacer.wrote(1.seconds)
        pacer.wrote(5.seconds)
        assertEquals(5.seconds + 1250.milliseconds, pacer.nextWriteAt())
    }
}
