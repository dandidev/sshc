package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the load run takes from `iostat -x`, with output as sysstat 12.8 writes it. */
class IostatTest {
    private val heading = "Device            r/s     rkB/s   rrqm/s  %rrqm r_await rareq-sz     w/s     wkB/s   wrqm/s  %wrqm w_await wareq-sz     d/s     dkB/s   drqm/s  %drqm d_await dareq-sz     f/s f_await  aqu-sz  %util"
    private fun line(device: String, writes: String, writeMillis: String, flushes: String, flushMillis: String, util: String) =
        "$device              8.37    167.70     4.21  33.49    0.40    20.05    $writes    334.58     5.19  60.10    $writeMillis    97.09    0.00      0.00     0.00   0.00    0.00     0.00    $flushes    $flushMillis    0.01   $util"
    private fun report(vararg lines: String) = (listOf("", heading) + lines).joinToString("\n")
    private val start = "Linux 7.3.6-arch1-2 (Archlinux) \t2026-12-06 \t_x86_64_\t(8 CPU)\n"

    private val text = start +
        report(line("sda", "3.42", "2.36", "0.86", "1.79", "0.51"), line("sda2", "9.00", "9.00", "9.00", "9.00", "9.00")) +
        report(line("sda", "120.00", "1.50", "40.00", "0.80", "12.30"), line("sda2", "0.39", "6.16", "0.00", "0.00", "0.10")) +
        report(line("sda2", "35.00", "2.50", "34.00", "2.00", "8.00"), line("sda", "0.00", "0.00", "0.00", "0.00", "0.00"))

    @Test
    fun `the report since the system started is left out and the device's line of each other report is read`() {
        assertEquals(
            listOf(DiskRow(120.0, 1.5, 40.0, 0.8, 12.3), DiskRow(0.0, 0.0, 0.0, 0.0, 0.0)),
            readIostat(text, "sda"),
        )
    }

    @Test
    fun `another device of the same reports is read by its own name`() {
        assertEquals(listOf(DiskRow(0.39, 6.16, 0.0, 0.0, 0.10), DiskRow(35.0, 2.5, 34.0, 2.0, 8.0)), readIostat(text, "sda2"))
    }

    @Test
    fun `a device that is not there and a text that is no iostat give no rows`() {
        assertEquals(emptyList(), readIostat(text, "nvme0n1"))
        assertEquals(emptyList(), readIostat("nothing here\n", "sda"))
        assertEquals(emptyList(), readIostat("", "sda"))
    }

    @Test
    fun `decimals written with a comma are read`() {
        val commas = (start + report(line("sda", "1,00", "1,00", "1,00", "1,00", "1,00")) + report(line("sda", "3,50", "2,25", "1,00", "0,75", "4,00")))
        assertEquals(listOf(DiskRow(3.5, 2.25, 1.0, 0.75, 4.0)), readIostat(commas, "sda"))
    }

    @Test
    fun `an iostat without flush columns still gives the writes`() {
        val old = listOf(
            "", "Device r/s w/s w_await %util", "sda 1.0 2.0 3.0 4.0",
            "", "Device r/s w/s w_await %util", "sda 1.0 5.0 6.0 7.0",
        ).joinToString("\n")
        assertEquals(listOf(DiskRow(5.0, 6.0, null, null, 7.0)), readIostat(old, "sda"))
    }

    @Test
    fun `a report without the write columns gives no row`() {
        val noWrites = "Device r/s\nsda 1.0\n\nDevice r/s\nsda 2.0\n"
        assertEquals(emptyList(), readIostat(noWrites, "sda"))
        val noWriteCount = "Device r/s w_await\nsda 1.0 1.0\n\nDevice r/s w_await\nsda 2.0 3.0\n"
        assertEquals(emptyList(), readIostat(noWriteCount, "sda"))
        val noWriteTime = "Device r/s w/s\nsda 1.0 1.0\n\nDevice r/s w/s\nsda 2.0 3.0\n"
        assertEquals(emptyList(), readIostat(noWriteTime, "sda"))
    }

    private fun row(second: Int) = StatusRow(second, 0, 0, 0, 0, LatencySummary(0, null, null, null), null, emptyList(), null)
    private fun disk(writes: Double) = DiskRow(writes, 1.0, null, null, null)

    @Test
    fun `the last report of the disk is the last second of the run`() {
        val rows = (1..4).map(::row).withDisk(listOf(disk(1.0), disk(2.0), disk(3.0), disk(4.0), disk(5.0)))
        assertEquals(listOf(2.0, 3.0, 4.0, 5.0), rows.map { it.disk?.writesPerSecond })
    }

    @Test
    fun `a second that iostat had no report for has none`() {
        val rows = (1..4).map(::row).withDisk(listOf(disk(7.0), disk(8.0)))
        assertEquals(listOf(null, null, 7.0, 8.0), rows.map { it.disk?.writesPerSecond })
    }

    @Test
    fun `no rows stay no rows and no disk leaves them as they are`() {
        assertEquals(emptyList(), emptyList<StatusRow>().withDisk(listOf(disk(1.0))))
        val rows = (1..2).map(::row)
        assertNull(rows.withDisk(emptyList()).first().disk)
        assertEquals(rows, rows.withDisk(emptyList()))
    }
}
