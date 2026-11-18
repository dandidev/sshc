@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.mkdir
import platform.posix.mkdtemp
import platform.posix.rmdir
import platform.posix.unlink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

private const val PID = 4242
private const val TICKS_PER_SECOND = 100L
private const val DIRECTORY_MODE = 0x1c0u // 0700

/** Fake `/proc` files, written in the format of the kernel. */
class ProcessSamplerTest {
    private val root = memScoped { mkdtemp("/tmp/sshc-proc-XXXXXX".cstr.ptr)!!.toKString() }
    private val written = mutableListOf<String>()
    private val directories = mutableListOf<String>()

    private fun directory(path: String) {
        mkdir(path, DIRECTORY_MODE)
        directories += path
    }

    private fun write(path: String, text: String) {
        val file = fopen(path, "w")!!
        fputs(text, file)
        fclose(file)
        if (path !in written) written += path
    }

    // utime and stime are fields 14 and 15; the name in parentheses holds a space and a parenthesis on purpose.
    private fun stat(ticks: Long) = "$PID (sshc (x).kexe) S 1 2 3 4 5 6 7 8 9 10 $ticks 0 0 0\n"

    private fun process(ticks: Long, residentKib: Long, threads: Map<String, Long>) {
        write("$root/$PID/stat", stat(ticks))
        write("$root/$PID/status", "Name:\tsshc\nVmRSS:\t   $residentKib kB\nThreads:\t2\n")
        threads.forEach { (tid, used) ->
            if ("$root/$PID/task/$tid" !in directories) directory("$root/$PID/task/$tid")
            write("$root/$PID/task/$tid/stat", stat(used))
        }
    }

    init {
        directory("$root/$PID")
        directory("$root/$PID/task")
    }

    @AfterTest
    fun cleanUp() {
        written.forEach { unlink(it) }
        directories.reversed().forEach { rmdir(it) }
        rmdir(root)
    }

    @Test
    fun `the first sample has memory but no CPU yet`() {
        process(ticks = 50, residentKib = 2048, threads = mapOf("1" to 50L))
        assertEquals(ProcessSample(null, null, 2048, threads = 1), ProcessSampler(PID, TICKS_PER_SECOND, root).sampleOrNull(0.seconds))
    }

    @Test
    fun `CPU is the time used since the last sample and the busiest thread is found`() {
        val sampler = ProcessSampler(PID, TICKS_PER_SECOND, root)
        process(ticks = 100, residentKib = 2048, threads = mapOf("1" to 10L, "2" to 90L))
        sampler.sampleOrNull(0.seconds)
        process(ticks = 250, residentKib = 3072, threads = mapOf("1" to 20L, "2" to 230L))

        val sample = sampler.sampleOrNull(2.seconds)!!

        assertEquals(75.0, sample.cpuPercent) // 150 ticks in 2 s at 100 ticks/s
        assertEquals(70.0, sample.busiestThreadCpuPercent) // thread 2: 140 ticks in 2 s
        assertEquals(3072, sample.residentKib)
    }

    @Test
    fun `a process that has ended gives no sample`() {
        assertNull(ProcessSampler(PID + 1, TICKS_PER_SECOND, root).sampleOrNull(0.seconds))
    }

    private fun threadSwitches(tid: String, voluntary: Long, involuntary: Long) =
        write("$root/$PID/task/$tid/status", "Name:\tsshc\nvoluntary_ctxt_switches:\t$voluntary\nnonvoluntary_ctxt_switches:\t$involuntary\n")

    @Test
    fun `open files and threads are counted and the switches of all threads are added up per second`() {
        directory("$root/$PID/fd")
        listOf("0", "1", "2", "3").forEach { write("$root/$PID/fd/$it", "") }
        val sampler = ProcessSampler(PID, TICKS_PER_SECOND, root)
        process(ticks = 10, residentKib = 1024, threads = mapOf("1" to 5L, "2" to 5L))
        threadSwitches("1", voluntary = 100, involuntary = 10)
        threadSwitches("2", voluntary = 200, involuntary = 20)
        val first = sampler.sampleOrNull(0.seconds)!!
        process(ticks = 20, residentKib = 1024, threads = mapOf("1" to 10L, "2" to 10L))
        threadSwitches("1", voluntary = 160, involuntary = 12)
        threadSwitches("2", voluntary = 340, involuntary = 28)

        val second = sampler.sampleOrNull(2.seconds)!!

        assertEquals(listOf(4, 2), listOf(first.openFiles, first.threads))
        assertNull(first.voluntarySwitchesPerSecond, "nothing to compare to yet")
        assertEquals(100.0, second.voluntarySwitchesPerSecond) // (60 + 140) in 2 s
        assertEquals(5.0, second.involuntarySwitchesPerSecond) // (2 + 8) in 2 s
    }
}
