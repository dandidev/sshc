package io.github.dandidev.sshc.ssh.internal

/**
 * A store that tells its owner when something arrives, so that a producer only stores and the loop decides
 * when work runs. [onFirstItem] runs only when it stops being empty; it holds at most [maxWeight], as
 * [weight] measures. Reactor thread only.
 */
internal class Inbox<T>(
    private val onFirstItem: () -> Unit,
    private val maxWeight: Int = Int.MAX_VALUE,
    private val weight: (T) -> Int = { 1 },
) {
    private val items = ArrayDeque<T>()
    private var storedWeight = 0

    val isEmpty: Boolean get() = items.isEmpty()

    /** Stores [item]; returns false if it doesn't fit. */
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
