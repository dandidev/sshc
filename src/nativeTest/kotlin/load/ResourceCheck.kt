package io.github.dandidev.sshc.load

/**
 * The server's resources before the bots came and after all of them had quit, to see whether it gave back what the
 * visits took. Memory is only reported: the allocator may keep it, which is no leak.
 */
internal data class ResourceCheck(val before: ProcessSample, val after: ProcessSample) {
    /** Whether the server has no more open files and threads than before the bots came. */
    val isReleased: Boolean get() = after.openFiles <= before.openFiles && after.threads <= before.threads

    /** Returns the figures before and after on one line. */
    fun toText(): String =
        "files ${before.openFiles} -> ${after.openFiles}, threads ${before.threads} -> ${after.threads}, " +
            "memory ${mibOf(before)} -> ${mibOf(after)} MiB"

    private fun mibOf(sample: ProcessSample) = tenthsOf(sample.residentKib / KIB_PER_MIB)
}
