@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import platform.posix.*
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val POLL_INTERVAL_MS = 50
private const val READ_BUFFER_BYTES = 4096
private const val STATUS_LINE_BYTES = 256
private const val RESIDENT_MEMORY_FIELD = "VmRSS:"
private const val NO_FD = -1
private const val EXEC_FAILED = 127
private val DEFAULT_TIMEOUT = 10.seconds

/**
 * A program started by a functional test, with its stdin and combined stdout/stderr on pipes.
 *
 * It exists because both the server and the OpenSSH client have to run as real processes, which
 * is the only way to observe their signals, exit codes and terminal output as a user would.
 */
class TestProcess(command: List<String>) {
    private val pid: Int
    private val input: Int
    private var output: Int
    private val received = StringBuilder()
    private var exitCode: Int? = null

    init {
        signal(SIGPIPE, SIG_IGN) // writing to a child that has exited must fail the test, not kill it
        val toChild = newPipe()
        val fromChild = newPipe()
        pid = memScoped {
            val argv = allocArray<CPointerVar<ByteVar>>(command.size + 1)
            command.forEachIndexed { i, argument -> argv[i] = argument.cstr.ptr }
            argv[command.size] = null
            val child = fork()
            if (child == 0) {
                dup2(toChild[0], STDIN_FILENO)
                dup2(fromChild[1], STDOUT_FILENO)
                dup2(fromChild[1], STDERR_FILENO)
                execvp(command[0], argv)
                _exit(EXEC_FAILED)
            }
            child
        }
        check(pid > 0) { "fork failed" }
        close(toChild[0])
        close(fromChild[1])
        input = toChild[1]
        output = fromChild[0]
    }

    /** Everything the process has printed so far. */
    val outputSoFar: String
        get() {
            readAvailable(waitMillis = 0)
            return received.toString()
        }

    fun send(text: String) {
        val bytes = text.encodeToByteArray()
        bytes.usePinned { write(input, it.addressOf(0), bytes.size.convert()) }
    }

    /** Closes the program's stdin, so it reads the end of its input. */
    fun closeInput() {
        close(input)
    }

    /** Waits until the output contains [text], and returns all output so far. */
    fun awaitOutput(text: String, timeout: Duration = DEFAULT_TIMEOUT): String {
        val start = TimeSource.Monotonic.markNow()
        while (text !in received) {
            if (start.elapsedNow() > timeout) fail("no '$text' within $timeout in output: $received")
            readAvailable(POLL_INTERVAL_MS)
        }
        return received.toString()
    }

    /** Stops reading the output, so the process finds its stdout closed. */
    fun closeOutput() {
        close(output)
        output = NO_FD
    }

    fun signal(signalNumber: Int) {
        kill(pid, signalNumber)
    }

    /** Waits for the process to end. Returns its exit code, or the negated signal that killed it. */
    fun awaitExit(timeout: Duration = DEFAULT_TIMEOUT): Int {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            exitCode?.let { return it }
            collectExit()
            if (exitCode == null && start.elapsedNow() > timeout) {
                kill(pid, SIGKILL)
                fail("still running after $timeout, output: $received")
            }
            readAvailable(POLL_INTERVAL_MS)
        }
    }

    /** How much memory the process holds right now, in KiB, as the kernel reports it. */
    val residentMemoryKib: Long
        get() {
            val file = fopen("/proc/$pid/status", "r") ?: fail("can't read the status of process $pid")
            try {
                memScoped {
                    val line = allocArray<ByteVar>(STATUS_LINE_BYTES)
                    while (fgets(line, STATUS_LINE_BYTES, file) != null) {
                        val text = line.toKString()
                        if (text.startsWith(RESIDENT_MEMORY_FIELD)) {
                            return text.removePrefix(RESIDENT_MEMORY_FIELD).trim().substringBefore(' ').toLong()
                        }
                    }
                }
            } finally {
                fclose(file)
            }
            fail("no $RESIDENT_MEMORY_FIELD in the status of process $pid")
        }

    val isRunning: Boolean
        get() {
            collectExit()
            return exitCode == null
        }

    private fun collectExit() {
        if (exitCode != null) return
        memScoped {
            val status = alloc<IntVar>()
            if (waitpid(pid, status.ptr, WNOHANG) == pid) {
                val signalled = status.value and 0x7f
                exitCode = if (signalled == 0) (status.value shr 8) and 0xff else -signalled
            }
        }
    }

    // Waits for output for at most waitMillis. With the output closed, it only waits.
    private fun readAvailable(waitMillis: Int) {
        memScoped {
            val fd = alloc<pollfd>()
            fd.fd = output
            fd.events = POLLIN.toShort()
            if (poll(fd.ptr, 1u, waitMillis) <= 0 || output == NO_FD) return
        }
        val buffer = ByteArray(READ_BUFFER_BYTES)
        val count = buffer.usePinned { read(output, it.addressOf(0), READ_BUFFER_BYTES.convert()) }.toInt()
        if (count > 0) received.append(buffer.decodeToString(0, count))
        else closeOutput()
    }

    private fun newPipe(): IntArray {
        val ends = IntArray(2)
        ends.usePinned { check(pipe(it.addressOf(0)) == 0) { "pipe failed" } }
        // so that later children don't inherit this one's pipe, which would hide the end of its output
        ends.forEach { fcntl(it, F_SETFD, FD_CLOEXEC) }
        return ends
    }
}
