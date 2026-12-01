package io.github.dandidev.sshc.screen

/**
 * What a terminal shows, row by row, as plain text without colors, and how it differs from what a test expects.
 *
 * Screen tests compare whole screens, so a wrong one has to be readable at a glance: this puts the
 * expected and the actual rows side by side. Kept apart from tmux, so it can be tested on its own.
 *
 * @property rows the rows from the top, without the empty rows below the last written one.
 */
data class TmuxScreen(val rows: List<String>) {
    /** How many rows are exactly [row]. */
    fun count(row: String): Int = rows.count { it == row }

    /** The lowest row with any text, or null on an empty screen. */
    val lastRow: String? get() = rows.lastOrNull()

    /**
     * Null if this screen is [expected], otherwise both side by side, with a mark on each row that
     * differs. Spaces at the end of a row don't count: a terminal doesn't show them.
     */
    fun differenceOrNull(expected: TmuxScreen): String? {
        if (rows == expected.rows) return null
        val height = maxOf(rows.size, expected.rows.size)
        val width = maxOf(EXPECTED_HEADER.length, expected.rows.maxOfOrNull { it.length } ?: 0)
        val lines = mutableListOf("  ${EXPECTED_HEADER.padEnd(width)} | $ACTUAL_HEADER")
        for (index in 0 until height) {
            val want = expected.rows.getOrNull(index)
            val got = rows.getOrNull(index)
            val mark = if (want == got) ' ' else DIFFERENCE_MARK
            lines += "$mark ${(want ?: MISSING_ROW).padEnd(width)} | ${got ?: MISSING_ROW}"
        }
        return lines.joinToString("\n")
    }

    companion object {
        private const val EXPECTED_HEADER = "expected"
        private const val ACTUAL_HEADER = "actual"
        private const val DIFFERENCE_MARK = '>'
        private const val MISSING_ROW = "~"

        /** The screen in [text], as tmux prints it: one row a line, the empty ones at the bottom dropped. */
        fun of(text: String): TmuxScreen = TmuxScreen(text.lines().map(String::trimEnd).dropLastWhile(String::isEmpty))

        /** A screen written out in a test, one row an argument. */
        fun of(vararg rows: String): TmuxScreen = TmuxScreen(rows.map(String::trimEnd).dropLastWhile(String::isEmpty))
    }
}
