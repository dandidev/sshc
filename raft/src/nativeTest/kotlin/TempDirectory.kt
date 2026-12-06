@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.mkdtemp
import platform.posix.system

/** A directory made for one test, which [delete] removes with what is in it. */
internal class TempDirectory {
    val path: String = "/tmp/raft-test-XXXXXX".encodeToByteArray().copyOf("/tmp/raft-test-XXXXXX".length + 1).usePinned {
        checkNotNull(mkdtemp(it.addressOf(0))).toKString()
    }

    fun delete() {
        system("rm -rf '$path'")
    }
}
