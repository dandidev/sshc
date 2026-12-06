@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.cluster

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread

// More than any file of the cluster's: a key is 32 bytes and the configuration a few lines.
private const val MAX_FILE_BYTES = 64 * 1024

/** Returns the bytes of the file at [path], at most 64 KiB of them, or null if it can't be opened. */
internal fun readFileOrNull(path: String): ByteArray? {
    val file = fopen(path, "rb") ?: return null
    try {
        val bytes = ByteArray(MAX_FILE_BYTES)
        val count = bytes.usePinned { fread(it.addressOf(0), 1.convert(), MAX_FILE_BYTES.convert(), file) }.toInt()
        return bytes.copyOf(count)
    } finally {
        fclose(file)
    }
}
