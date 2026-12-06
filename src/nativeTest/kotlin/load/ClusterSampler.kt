package io.github.dandidev.sshc.load

import kotlin.time.Duration

/**
 * One moment of the nodes of a run, measured together: the [total] is what they use as one server (the CPU, memory,
 * files, threads and switches added up, and the busiest thread of all of them), and [nodes] has each node's own
 * sample, or null for one that couldn't be read.
 */
internal data class ClusterSample(val total: ProcessSample, val nodes: List<ProcessSample?>)

/**
 * Measures the nodes of a run, one process each, as one server: with a single node its total is that node's own
 * sample, so a run on several nodes has the same figures as one on a single node and the two can be compared.
 *
 * @param samplers one for each node: the sample of the node at the given time, or null once it has ended.
 */
internal class ClusterSampler(private val samplers: List<(Duration) -> ProcessSample?>) {
    /** The nodes at time [now], or null if none of them can be read. */
    fun sampleOrNull(now: Duration): ClusterSample? {
        val nodes = samplers.map { it(now) }
        val live = nodes.filterNotNull().takeIf { it.isNotEmpty() } ?: return null
        return ClusterSample(totalOf(live), nodes)
    }

    companion object {
        /** Returns the sampler of the nodes whose processes [processes] measure. */
        fun of(processes: List<ProcessSampler>): ClusterSampler = ClusterSampler(processes.map { sampler -> { now -> sampler.sampleOrNull(now) } })
    }
}

// What is not measured yet in any of them stays unknown, and what is in some of them is added up.
private fun totalOf(samples: List<ProcessSample>) = ProcessSample(
    cpuPercent = samples.mapNotNull { it.cpuPercent }.takeIf { it.isNotEmpty() }?.sum(),
    busiestThreadCpuPercent = samples.mapNotNull { it.busiestThreadCpuPercent }.maxOrNull(),
    residentKib = samples.sumOf { it.residentKib },
    openFiles = samples.sumOf { it.openFiles },
    threads = samples.sumOf { it.threads },
    voluntarySwitchesPerSecond = samples.mapNotNull { it.voluntarySwitchesPerSecond }.takeIf { it.isNotEmpty() }?.sum(),
    involuntarySwitchesPerSecond = samples.mapNotNull { it.involuntarySwitchesPerSecond }.takeIf { it.isNotEmpty() }?.sum(),
)
