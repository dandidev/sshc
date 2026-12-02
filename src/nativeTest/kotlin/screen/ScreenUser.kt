package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.TestServer
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal const val SCREEN_COLUMNS = 80
internal const val SCREEN_ROWS = 24

private const val LOCALHOST = "127.0.0.1"
private const val NO_FILE = "/dev/null"

// Runs the client, then shows how it exited and keeps the window, which tmux would close with its screen.
private const val SHOW_EXIT_AND_STAY = "\"$@\"; echo \"exit $?\"; exec cat"
private const val RLWRAP_ON = "/rlwrap on"
private const val RLWRAP_ON_REPLY = "* rlwrap on"
private val POLL_INTERVAL = 50.milliseconds
private val DEFAULT_TIMEOUT = 5.seconds

/** Which client a test user runs, as docs/commands.md tells users to. */
enum class ClientKind {
    /** `ssh -T`, with the terminal editing the line, and the server's default output. */
    PLAIN,

    /** `rlwrap -A ssh -T`, with readline editing the line, and `/rlwrap on`. */
    RLWRAP,
}

/**
 * One person in the club, typing into a real terminal and reading what it shows.
 *
 * It exists so that screen tests read like what a user does: type, press Enter, look at the screen.
 * Each user runs OpenSSH in a tmux window, with `rlwrap` in front of it for [ClientKind.RLWRAP], and
 * checks the server's host key. Nothing comes from the user's own configuration: no ssh config, no
 * inputrc, and a history file of its own.
 *
 * @property name the SSH username, which is also the nick while it is free.
 * @property kind the client this user runs.
 */
class ScreenUser(private val tmux: Tmux, server: TestServer, val name: String, val kind: ClientKind) {
    init {
        tmux.open(name, SCREEN_COLUMNS, SCREEN_ROWS, commandFor(server))
        awaitScreen("the welcome") { screen -> screen.rows.any { "Welcome, $name!" in it } }
        if (kind == ClientKind.RLWRAP) {
            type(RLWRAP_ON)
            pressEnter()
            awaitScreen("the reply to $RLWRAP_ON") { it.count(RLWRAP_ON_REPLY) == 1 }
        }
    }

    /** Types [text] without pressing Enter. */
    fun type(text: String) = tmux.type(name, text)

    /** Presses Enter [times] times. */
    fun pressEnter(times: Int = 1) = tmux.press(name, "Enter", times)

    /** Presses Backspace [times] times. */
    fun backspace(times: Int) = tmux.press(name, "BSpace", times)

    /** Ctrl-R: the terminal shows the line being typed again, or readline searches its history. */
    fun pressCtrlR() = tmux.press(name, "C-r")

    /** What the terminal shows now. */
    fun screen(): TmuxScreen = tmux.capture(name)

    /** Where the cursor is now: column and row, from 0. */
    fun cursor(): Pair<Int, Int> = tmux.cursor(name)

    /** Waits until the screen meets [condition], and returns it; fails with the last screen, saying [what] was awaited. */
    fun awaitScreen(what: String, timeout: Duration = DEFAULT_TIMEOUT, condition: (TmuxScreen) -> Boolean): TmuxScreen {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            val screen = screen()
            if (condition(screen)) return screen
            if (start.elapsedNow() > timeout) fail("no $what on $name's screen within $timeout:\n${screen.rows.joinToString("\n")}")
            sleepFor(POLL_INTERVAL)
        }
    }

    /**
     * Waits until the screen is [expected], row by row, with the cursor at [cursor] if given. Fails with
     * both screens side by side, as they were when the time ran out.
     */
    fun awaitScreen(expected: TmuxScreen, cursor: Pair<Int, Int>? = null, timeout: Duration = DEFAULT_TIMEOUT) {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            val screen = screen()
            val difference = screen.differenceOrNull(expected)
            val actualCursor = cursor?.let { cursor() }
            if (difference == null && actualCursor == cursor) return
            if (start.elapsedNow() > timeout) {
                val cursorNote = if (actualCursor == cursor) "" else "\ncursor: expected $cursor, actual $actualCursor"
                fail("$name's screen isn't the expected one within $timeout:\n${difference ?: "(the rows match)"}$cursorNote")
            }
            sleepFor(POLL_INTERVAL)
        }
    }

    private fun commandFor(server: TestServer): List<String> {
        val ssh = listOf(
            "ssh", "-T", "-F", NO_FILE,
            "-i", server.clientKeyPathOf(name),
            "-p", server.port.toString(),
            "-o", "BatchMode=yes",
            "-o", "IdentitiesOnly=yes",
            "-o", "GlobalKnownHostsFile=$NO_FILE",
            "-o", "UserKnownHostsFile=${server.knownHostsPath}",
            "-o", "LogLevel=ERROR",
            "$name@$LOCALHOST",
        )
        val client = when (kind) {
            ClientKind.PLAIN -> ssh
            ClientKind.RLWRAP -> listOf("env", "INPUTRC=$NO_FILE", "rlwrap", "-A", "-H", tmux.fileFor("$name.history")) + ssh
        }
        return listOf("sh", "-c", SHOW_EXIT_AND_STAY, "sh") + client
    }
}

// Waiting between two looks at the screen; screen tests have no event to wait on.
private fun sleepFor(duration: Duration) {
    platform.posix.usleep((duration.inWholeMicroseconds).toUInt())
}
