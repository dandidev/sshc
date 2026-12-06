@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.raft.internal

import io.github.dandidev.sshc.raft.StorageException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EEXIST
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.S_IRUSR
import platform.posix.S_IWUSR
import platform.posix.S_IXUSR
import platform.posix.close
import platform.posix.errno
import platform.posix.fdatasync
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.mkdir
import platform.posix.open
import platform.posix.read
import platform.posix.rename
import platform.posix.strerror
import platform.posix.unlink
import platform.posix.write
import kotlinx.cinterop.toKString

// The thin adapter over POSIX files: it turns every error into a StorageException, which the program must not survive.

private fun fail(what: String, path: String): Nothing =
    throw StorageException("$what $path: ${strerror(errno)?.toKString()}")

/** A file opened for reading and appending, which is created if it isn't there. */
internal class PosixFile(private val path: String) {
    private val fd = open(path, O_RDWR or O_CREAT, S_IRUSR or S_IWUSR).also { if (it < 0) fail("cannot open", path) }

    /** The size of the file now. */
    val size: Long get() = lseek(fd, 0, SEEK_END).also { if (it < 0) fail("cannot seek in", path) }

    /** Returns the whole file. */
    fun readAll(): ByteArray {
        val bytes = ByteArray(size.toInt())
        if (lseek(fd, 0, SEEK_SET) < 0) fail("cannot seek in", path)
        var done = 0
        bytes.usePinned { pinned ->
            while (done < bytes.size) {
                val count = read(fd, pinned.addressOf(done), (bytes.size - done).convert())
                if (count <= 0L) fail("cannot read", path)
                done += count.toInt()
            }
        }
        return bytes
    }

    /** Writes [bytes] at the end. */
    fun append(bytes: ByteArray) {
        if (lseek(fd, 0, SEEK_END) < 0) fail("cannot seek in", path)
        var done = 0
        bytes.usePinned { pinned ->
            while (done < bytes.size) {
                val count = write(fd, pinned.addressOf(done), (bytes.size - done).convert())
                if (count <= 0L) fail("cannot write", path)
                done += count.toInt()
            }
        }
    }

    /** Cuts the file to [length] bytes. */
    fun truncate(length: Long) {
        if (ftruncate(fd, length) != 0) fail("cannot truncate", path)
    }

    /** Waits until what was written is on the disk. */
    fun sync() {
        if (fdatasync(fd) != 0) fail("cannot sync", path)
    }

    fun close() {
        close(fd)
    }
}

/** Makes the directory [path] if it isn't there. */
internal fun makeDirectory(path: String) {
    if (mkdir(path, (S_IRUSR or S_IWUSR or S_IXUSR).convert()) != 0 && errno != EEXIST) fail("cannot make", path)
}

/** Returns the bytes of the file [path], or null if there is no such file. */
internal fun readFileOrNull(path: String): ByteArray? {
    if (open(path, O_RDONLY).also { if (it >= 0) close(it) } < 0) return null
    return PosixFile(path).let { file -> file.readAll().also { file.close() } }
}

/** Replaces the file [name] in [directory] with [bytes] so that a reader sees the old file or the new one, never part of it. */
internal fun replaceFile(directory: String, name: String, bytes: ByteArray) {
    val temporary = "$directory/$name.new"
    unlink(temporary)
    val file = PosixFile(temporary)
    try {
        file.append(bytes)
        file.sync()
    } finally {
        file.close()
    }
    if (rename(temporary, "$directory/$name") != 0) fail("cannot rename", temporary)
    syncDirectory(directory)
}

/** Waits until the names in [directory] are on the disk. */
internal fun syncDirectory(directory: String) {
    val fd = open(directory, O_RDONLY)
    if (fd < 0) fail("cannot open", directory)
    try {
        if (fsync(fd) != 0) fail("cannot sync", directory)
    } finally {
        close(fd)
    }
}
