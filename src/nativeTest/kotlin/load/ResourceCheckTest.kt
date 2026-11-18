package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResourceCheckTest {
    private fun sample(files: Int, threads: Int, rssKib: Long = 20480) =
        ProcessSample(cpuPercent = 0.0, busiestThreadCpuPercent = 0.0, residentKib = rssKib, openFiles = files, threads = threads)

    private val before = sample(files = 6, threads = 6)

    @Test
    fun `the resources are released when the files and threads are back to where they were`() {
        assertTrue(ResourceCheck(before, sample(files = 6, threads = 6)).isReleased)
        assertTrue(ResourceCheck(before, sample(files = 5, threads = 6)).isReleased, "fewer is no fault")
    }

    @Test
    fun `a file or a thread left over is not released`() {
        assertFalse(ResourceCheck(before, sample(files = 7, threads = 6)).isReleased)
        assertFalse(ResourceCheck(before, sample(files = 6, threads = 7)).isReleased)
    }

    @Test
    fun `memory is only reported and not judged`() {
        val check = ResourceCheck(before, sample(files = 6, threads = 6, rssKib = 20480 + 3 * 1024))
        assertTrue(check.isReleased)
        assertEquals("files 6 -> 6, threads 6 -> 6, memory 20.0 -> 23.0 MiB", check.toText())
    }
}
