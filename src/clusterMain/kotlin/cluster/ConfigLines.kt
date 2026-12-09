package io.github.dandidev.sshc.cluster

import kotlin.time.Duration

private const val COMMENT_MARK = '#'

/**
 * The `name=value` lines of a config file, which [take] hands out one name at a time so that what is left over is
 * what the file has too much of; the one reading of the files of a cluster and of a node. Whoever reads a file only.
 */
internal class ConfigLines private constructor(
    private val label: String,
    private val note: (String) -> Unit,
    private val values: MutableMap<String, String>,
) {
    /** Returns the value of [name] and forgets the name, or null if the file has no such line. */
    fun take(name: String): String? = values.remove(name)

    /** Returns the lines that nobody has taken, as they are. */
    fun left(): Map<String, String> = values.toMap()

    /** Tells [note] that this config is wrong because of [reason], and returns null, which is what a parse then returns. */
    fun <T : Any> fail(reason: String): T? {
        note("$label: $reason")
        return null
    }

    companion object {
        /**
         * Returns the lines of [text], which are `name=value`; empty lines and lines starting with `#` are skipped; or
         * null, having told [note] why with [label] in front, if a line has no name or a name comes twice.
         */
        fun parseOrNull(text: String, label: String, note: (String) -> Unit): ConfigLines? {
            val lines = ConfigLines(label, note, mutableMapOf())
            for (line in text.lines().map(String::trim).filter { it.isNotEmpty() && it.first() != COMMENT_MARK }) {
                val name = line.substringBefore('=').trim()
                if (name.isEmpty() || '=' !in line) return lines.fail<ConfigLines>("this line is not name=value: $line")
                if (lines.values.put(name, line.substringAfter('=').trim()) != null) return lines.fail<ConfigLines>("$name is given twice")
            }
            return lines
        }

        /** Returns [text] as a whole number, or null if it is none. */
        fun numberOrNull(text: String): Long? = text.toLongOrNull()

        /** Returns [text] as a time (`50ms`, `10s`) that is in [range], or null if it is none or isn't. */
        fun durationOrNull(text: String, range: ClosedRange<Duration>): Duration? =
            Duration.parseOrNull(text)?.takeIf { it in range }
    }
}
