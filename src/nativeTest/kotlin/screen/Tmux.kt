@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.TestProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.mkdtemp
import platform.posix.rmdir
import platform.posix.unlink
import kotlin.test.fail

private const val TMUX = "tmux"
private const val NO_CONFIG = "/dev/null"
private const val SOCKET_NAME = "tmux.sock"
private const val CURSOR_FORMAT = "#{cursor_x},#{cursor_y}"

/**
 * A tmux server of its own, which runs each test user's client in a real terminal of a fixed size.
 *
 * Screen tests need what a user sees, after a terminal has carried out every code, and they need a
 * real pseudo-terminal, since the client's line editing and `rlwrap` only work on one. tmux gives both
 * without a display, from commands. Its own socket and no configuration keep it apart from any tmux
 * the user runs, and from their settings.
 */
class Tmux {
    private val directory = memScoped { mkdtemp("/tmp/sshc-screen-XXXXXX".cstr.ptr)?.toKString() } ?: error("mkdtemp failed")
    private val socket = "$directory/$SOCKET_NAME"
    private val files = mutableListOf<String>()

    /** A file in this server's own directory for a client, which [close] removes. */
    fun fileFor(name: String): String = "$directory/$name".also { files += it }

    /** Starts [command] in a new window called [name], [columns] wide and [rows] high. */
    fun open(name: String, columns: Int, rows: Int, command: List<String>) {
        run(listOf("new-session", "-d", "-s", name, "-x", "$columns", "-y", "$rows", "--") + command)
    }

    /** Types [text] into [name]'s window as keys, each character as it is. */
    fun type(name: String, text: String) = run(listOf("send-keys", "-t", name, "-l", text))

    /**
     * Presses a key [times] times in [name]'s window, by its tmux name, such as `Enter`, `BSpace` or
     * `C-r`. One command for all of them: a tmux command once failed to finish among many started in a row.
     */
    fun press(name: String, key: String, times: Int = 1) = run(listOf("send-keys", "-t", name) + List(times) { key })

    /** What [name]'s window shows now, without colors. */
    fun capture(name: String): TmuxScreen = TmuxScreen.of(run(listOf("capture-pane", "-p", "-t", name)))

    /** Where the cursor is in [name]'s window: column and row, from 0. */
    fun cursor(name: String): Pair<Int, Int> {
        val (column, row) = run(listOf("display-message", "-p", "-t", name, CURSOR_FORMAT)).trim().split(',')
        return column.toInt() to row.toInt()
    }

    /** Stops the server with every window in it, and removes its files. */
    fun close() {
        runCatching { run(listOf("kill-server")) }
        files.forEach { unlink(it) }
        unlink(socket)
        rmdir(directory)
    }

    // Runs one tmux command against this server and returns what it printed; a failed one fails the test.
    private fun run(arguments: List<String>): String {
        val process = TestProcess(listOf(TMUX, "-f", NO_CONFIG, "-S", socket) + arguments)
        val exitCode = process.awaitExit()
        val output = process.outputSoFar
        if (exitCode != 0) fail("tmux ${arguments.joinToString(" ")} failed with $exitCode: $output")
        return output
    }
}
