@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load.fault

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.O_RDONLY
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.lseek
import platform.posix.open
import platform.posix.read

private const val READ_BUFFER_BYTES = 8192

/** The end of the file [path] that another process writes: what it has added since the last read. One thread only. */
internal class FileTail(private val path: String) {
    private var readOffset = 0L
    private val partialLine = StringBuilder()

    /** Returns the whole lines added to the file since the last call; none if it isn't there yet. */
    fun takeNewLines(): List<String> {
        val fd = open(path, O_RDONLY)
        if (fd < 0) return emptyList()
        lseek(fd, readOffset, SEEK_SET)
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (true) {
            val count = buffer.usePinned { read(fd, it.addressOf(0), READ_BUFFER_BYTES.toULong()) }
            if (count <= 0) break
            readOffset += count
            partialLine.append(buffer.decodeToString(0, count.toInt())) // a character cut in two only spoils that line
        }
        close(fd)
        val end = partialLine.lastIndexOf('\n')
        if (end < 0) return emptyList()
        val lines = partialLine.substring(0, end).split('\n')
        partialLine.deleteRange(0, end + 1)
        return lines
    }
}
