package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The nodes of a run measured as one server. */
class ClusterSamplerTest {
    private fun sample(cpu: Double?, thread: Double?, rss: Long, files: Int = 10, threads: Int = 4, wake: Double? = 1.0, preempt: Double? = 0.5) =
        ProcessSample(cpu, thread, rss, files, threads, wake, preempt)

    private fun sampler(vararg nodes: ProcessSample?) = ClusterSampler(nodes.map { node -> { _: Duration -> node } })

    @Test
    fun `with one node the total is that node's own sample`() {
        val node = sample(cpu = 12.5, thread = 9.0, rss = 2048)
        assertEquals(ClusterSample(node, listOf(node)), sampler(node).sampleOrNull(1.seconds))
    }

    @Test
    fun `the total adds up what the nodes use and takes the busiest thread of all`() {
        val total = sampler(sample(40.0, 30.0, 1000, 10, 4, 5.0, 1.0), sample(20.0, 35.0, 3000, 7, 5, 6.0, 2.0)).sampleOrNull(1.seconds)!!.total
        assertEquals(sample(cpu = 60.0, thread = 35.0, rss = 4000, files = 17, threads = 9, wake = 11.0, preempt = 3.0), total)
    }

    @Test
    fun `what no node has measured yet is unknown in the total`() {
        val total = sampler(sample(null, null, 1000, wake = null, preempt = null), sample(null, null, 500, wake = null, preempt = null)).sampleOrNull(0.seconds)!!.total
        assertEquals(sample(null, null, 1500, files = 20, threads = 8, wake = null, preempt = null), total)
    }

    @Test
    fun `a node that has ended is left out of the total and null among the nodes`() {
        val live = sample(10.0, 5.0, 1000)
        val result = sampler(live, null).sampleOrNull(1.seconds)!!
        assertEquals(live, result.total)
        assertEquals(listOf(live, null), result.nodes)
    }

    @Test
    fun `no sample when every node has ended`() {
        assertNull(sampler(null, null).sampleOrNull(1.seconds))
    }

    @Test
    fun `each node is asked at the time of the sample`() {
        val asked = mutableListOf<Duration>()
        ClusterSampler(listOf({ now -> asked += now; null }, { now -> asked += now; null })).sampleOrNull(7.seconds)
        assertEquals(listOf(7.seconds, 7.seconds), asked)
    }
}
