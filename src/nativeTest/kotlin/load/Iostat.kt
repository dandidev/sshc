package io.github.dandidev.sshc.load

private const val DEVICE_HEADER = "Device"
private const val WRITES_PER_SECOND = "w/s"
private const val WRITE_MILLIS = "w_await"
private const val FLUSHES_PER_SECOND = "f/s"
private const val FLUSH_MILLIS = "f_await"
private const val UTILIZATION = "%util"

/**
 * One second of the disk that holds the Raft logs, as `iostat -x` reports it.
 *
 * @property writesPerSecond writes the device completed per second.
 * @property writeMillis how long a write took on average, in ms, from the request to its end.
 * @property flushesPerSecond flushes the device completed per second, or null if this `iostat` doesn't tell.
 * @property flushMillis how long a flush took on average, in ms, or null if this `iostat` doesn't tell.
 * @property utilPercent the share of the second that the device was busy.
 */
internal data class DiskRow(
    val writesPerSecond: Double,
    val writeMillis: Double,
    val flushesPerSecond: Double?,
    val flushMillis: Double?,
    val utilPercent: Double?,
)

/**
 * Returns what [text], the output of `iostat -x -d -p <device> 1`, says of [device], one row for each report after the
 * first, which is the average since the system started. The columns are found by their names in each report's heading.
 * A report that has no line for the device, or no write columns, gives no row; decimals may be written with a comma.
 */
internal fun readIostat(text: String, device: String): List<DiskRow> {
    val reports = mutableListOf<MutableList<List<String>>>()
    for (words in text.lines().map { it.trim().split(Regex("\\s+")) }) {
        when (words.first()) {
            DEVICE_HEADER -> reports += mutableListOf(words)
            else -> reports.lastOrNull()?.add(words)
        }
    }
    return reports.drop(1).mapNotNull { report ->
        val heading = report.first()
        val line = report.drop(1).firstOrNull { it.first() == device } ?: return@mapNotNull null
        fun valueOf(name: String): Double? = heading.indexOf(name).takeIf { it > 0 }?.let { line.getOrNull(it) }?.replace(',', '.')?.toDoubleOrNull()
        DiskRow(
            writesPerSecond = valueOf(WRITES_PER_SECOND) ?: return@mapNotNull null,
            writeMillis = valueOf(WRITE_MILLIS) ?: return@mapNotNull null,
            flushesPerSecond = valueOf(FLUSHES_PER_SECOND),
            flushMillis = valueOf(FLUSH_MILLIS),
            utilPercent = valueOf(UTILIZATION),
        )
    }
}

/**
 * Returns the rows of the run with the disk of the same second added, the last report of [disk] being the run's last
 * second: `iostat` is stopped just after the run, and starts a moment before it, so counting from the end is the
 * closest the two clocks can be put together. A second with no report has none.
 */
internal fun List<StatusRow>.withDisk(disk: List<DiskRow>): List<StatusRow> {
    val lastSecond = lastOrNull()?.second ?: return this
    return map { row -> row.copy(disk = disk.getOrNull(disk.size - lastSecond + row.second - 1)) }
}
