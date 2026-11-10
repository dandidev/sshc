package io.github.dandidev.sshc.ssh.internal

/**
 * A small store that tells its owner when something arrives in it.
 *
 * It exists so the event loop decides when work runs: whoever produces something only stores it, and
 * the loop takes it at its own time. A [LoggedInClient] keeps its client's input in one until the program
 * takes it; the chat tells about a user's events the same way. [onFirstItem] runs only when the store stops being empty, so an
 * owner is told once however much arrives. [tryPut] refuses what would take the store over [maxWeight],
 * as measured by [weight]. Reactor thread only.
 */
internal class Inbox<T>(
    private val onFirstItem: () -> Unit,
    private val maxWeight: Int = Int.MAX_VALUE,
    private val weight: (T) -> Int = { 1 },
) {
    private val items = ArrayDeque<T>()
    private var storedWeight = 0

    /** Whether nothing is stored. */
    val isEmpty: Boolean get() = items.isEmpty()

    /** Stores [item] and returns true, or returns false if it doesn't fit. */
    fun tryPut(item: T): Boolean {
        val itemWeight = weight(item)
        if (itemWeight > maxWeight - storedWeight) return false
        val wasEmpty = items.isEmpty()
        items.addLast(item)
        storedWeight += itemWeight
        if (wasEmpty) onFirstItem()
        return true
    }

    /** Returns everything stored, oldest first, and empties the store. */
    fun takeAll(): List<T> {
        val taken = items.toList()
        items.clear()
        storedWeight = 0
        return taken
    }
}
