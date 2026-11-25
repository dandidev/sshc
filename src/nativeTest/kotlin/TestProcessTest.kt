@file:OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class, NativeRuntimeApi::class)

package io.github.dandidev.sshc

import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newFixedThreadPoolContext
import kotlinx.coroutines.runBlocking
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals

private const val STARTS = 100
private const val BUSY_THREADS = 4
private const val ALLOCATIONS_PER_COLLECTION = 1000

class TestProcessTest {
    // A start can fall into a garbage collection that another thread asked for; the new process must not take part in it.
    @Test
    fun `a program starts every time while other threads keep the garbage collector busy`() {
        val threads = newFixedThreadPoolContext(BUSY_THREADS, "busy")
        runBlocking {
            val busy = List(BUSY_THREADS) {
                launch(threads) {
                    while (isActive) {
                        List(ALLOCATIONS_PER_COLLECTION) { "line $it" }
                        GC.collect()
                    }
                }
            }
            try {
                repeat(STARTS) { assertEquals(0, TestProcess(listOf("true")).awaitExit(), "start ${it + 1} of $STARTS") }
            } finally {
                busy.forEach { it.cancelAndJoin() }
                threads.close()
            }
        }
    }
}
