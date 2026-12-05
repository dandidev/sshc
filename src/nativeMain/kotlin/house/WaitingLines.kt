package io.github.dandidev.sshc.house

import kotlin.time.Duration

/**
 * One person's lines that the club hasn't answered yet, oldest first, each with when it was sent: the club answers in
 * the order it was asked, so an answer is the oldest one's. The message limit bounds how fast they come, and the
 * reception gives up on the oldest after [LINE_GIVEN_UP_AFTER], so they need no limit of their own. Reactor thread
 * only.
 */
internal class WaitingLines(private val clock: () -> Duration) {
    private class WaitingLine(val text: String, val since: Duration) {
        var isTold = false
    }

    private val lines = ArrayDeque<WaitingLine>()

    /** Whether the oldest line has waited so long that it is given up. */
    val isOverdue: Boolean get() = lines.firstOrNull()?.let { clock() - it.since >= LINE_GIVEN_UP_AFTER } == true

    /** Notes that [line] has just been sent to the club. */
    fun add(line: String) {
        lines.addLast(WaitingLine(line, clock()))
    }

    /** Takes out the oldest line, as it is answered, and returns it if the person was told that it waits, else null. */
    fun answered(): String? = lines.removeFirstOrNull()?.takeIf { it.isTold }?.text

    /** Returns the lines that have waited long enough to be told so and haven't been, and counts them as told. */
    fun takeToTell(): List<String> {
        val now = clock()
        val due = lines.filter { !it.isTold && now - it.since >= WAITING_TOLD_AFTER }
        due.forEach { it.isTold = true }
        return due.map { it.text }
    }

    /** Takes out every line, as none will be waited for any more, and returns them. */
    fun takeAll(): List<String> = lines.map { it.text }.also { lines.clear() }

    /** Returns when there is next something to tell or to give up, or null if no line waits. */
    fun dueAt(): Duration? {
        val oldest = lines.firstOrNull() ?: return null
        val toTell = lines.firstOrNull { !it.isTold }?.let { it.since + WAITING_TOLD_AFTER }
        return minOf(oldest.since + LINE_GIVEN_UP_AFTER, toTell ?: Duration.INFINITE)
    }
}
