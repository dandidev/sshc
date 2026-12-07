@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load.fault

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.addressOf
import platform.posix.O_APPEND
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_WRONLY
import platform.posix.SEEK_SET
import platform.posix.WNOHANG
import platform.posix.close
import platform.posix.kill
import platform.posix.lseek
import platform.posix.open
import platform.posix.read
import platform.posix.waitpid
import spawn.spawn_program

private const val READ_BUFFER_BYTES = 8192
private const val LOG_FILE_MODE = 420 // 0644: the user may read and write it, everyone else read it

/**
 * The process of the node numbered [number], started with [command] and writing what it says to the end of the file
 * [logPath], which keeps the lines of every start; [takeNewLines] reads them. Fault program's thread only.
 */
internal class NodeProcess(val number: Int, private val command: List<String>, private val logPath: String) {
    private var readOffset = 0L
    private val partialLine = StringBuilder()

    /** The process of the node, or null if it doesn't run. */
    var pid: Int? = null
        private set

    /** Whether the node's process runs, frozen or not. */
    val isRunning: Boolean get() = pid != null

    /** Starts the node's process; throws [IllegalStateException] if it runs already or can't be started. */
    fun start() {
        check(pid == null) { "node $number runs already" }
        val output = open(logPath, O_WRONLY or O_CREAT or O_APPEND, LOG_FILE_MODE)
        val input = open("/dev/null", O_RDONLY)
        check(output >= 0 && input >= 0) { "can't open the log $logPath of node $number" }
        val started = memScoped {
            val argv = allocArray<CPointerVar<ByteVar>>(command.size + 1)
            command.forEachIndexed { i, argument -> argv[i] = argument.cstr.ptr }
            argv[command.size] = null
            spawn_program(argv, input, output)
        }
        close(output)
        close(input)
        check(started > 0) { "can't start node $number: ${command.first()}" }
        pid = started
    }

    /** Sends [signal] to the node's process, if it runs. */
    fun signal(signal: Int) {
        pid?.let { kill(it, signal) }
    }

    /** Returns whether the node's process has ended since the last call, and takes note that it doesn't run. */
    fun tryReapExited(): Boolean {
        val running = pid ?: return false
        val ended = memScoped { waitpid(running, alloc<IntVar>().ptr, WNOHANG) == running }
        if (ended) pid = null
        return ended
    }

    /** Returns the whole lines the node has written to its log since the last call. */
    fun takeNewLines(): List<String> {
        val fd = open(logPath, O_RDONLY)
        if (fd < 0) return emptyList()
        lseek(fd, readOffset, SEEK_SET)
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (true) {
            val count = buffer.usePinned { read(fd, it.addressOf(0), READ_BUFFER_BYTES.toULong()) }
            if (count <= 0) break
            readOffset += count
            partialLine.append(buffer.decodeToString(0, count.toInt()))
        }
        close(fd)
        val end = partialLine.lastIndexOf('\n')
        if (end < 0) return emptyList()
        val lines = partialLine.substring(0, end).split('\n')
        partialLine.deleteRange(0, end + 1)
        return lines
    }
}
