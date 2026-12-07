@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load.fault

import io.github.dandidev.sshc.cluster.temporaryDirectory
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import kotlin.test.Test
import kotlin.test.assertEquals

class FileTailTest {
    private val path = "${temporaryDirectory()}/tail.txt"
    private val tail = FileTail(path)

    private fun append(text: String) {
        val file = checkNotNull(fopen(path, "a"))
        fputs(text, file)
        fclose(file)
    }

    @Test
    fun `the lines added since the last read are taken and a line not ended yet waits for its end`() {
        assertEquals(emptyList(), tail.takeNewLines(), "no file yet")
        append("one\ntwo\nthr")
        assertEquals(listOf("one", "two"), tail.takeNewLines())
        assertEquals(emptyList(), tail.takeNewLines())
        append("ee\n")
        assertEquals(listOf("three"), tail.takeNewLines())
    }

    @Test
    fun `the follower reads the events and skips what is no event`() {
        val directory = temporaryDirectory()
        val follower = FaultFollower(directory)
        val file = checkNotNull(fopen("$directory/$FAULT_EVENTS_FILE", "a"))
        fputs(FaultEvent(kotlin.time.Duration.ZERO, FaultEventKind.KILLED, 2).toLine() + "\nnoise\n", file)
        fclose(file)
        assertEquals(listOf(FaultEvent(kotlin.time.Duration.ZERO, FaultEventKind.KILLED, 2)), follower.takeNew())
    }
}
