package io.github.dandidev.sshc.load.fault

import kotlin.time.Duration

@DslMarker
internal annotation class FaultDsl

/** A fault plan by name: the steps done to the nodes one after the other while the bots chat. */
internal data class FaultPlan(val name: String, val steps: List<FaultStep>)

/** Builds the steps of a fault plan; see [faults]. */
@FaultDsl
internal class FaultPlanBuilder {
    private val steps = mutableListOf<FaultStep>()

    /** The node that is the leader when the step comes. */
    val leader: NodeRef = NodeRef.Leader

    /** A running node that is not the leader when the step comes. */
    val follower: NodeRef = NodeRef.Follower

    /** Returns the node numbered [number], from 1. */
    fun node(number: Int): NodeRef {
        require(number >= 1) { "nodes are numbered from 1, got $number" }
        return NodeRef.Numbered(number)
    }

    /** Does nothing for [duration]. */
    fun wait(duration: Duration) {
        steps += FaultStep.Wait(duration)
    }

    /** Kills [node] at once, as a crash does; returns the node it was, for the steps after. */
    fun kill(node: NodeRef): NodeRef = add(FaultStep.Kill(node))

    /** Asks [node] to stop and waits until it has; returns the node it was, for the steps after. */
    fun stop(node: NodeRef): NodeRef = add(FaultStep.Stop(node))

    /** Freezes [node] for [duration]; returns the node it was, for the steps after. */
    fun freeze(node: NodeRef, duration: Duration): NodeRef {
        require(duration.isPositive()) { "a freeze must last, got $duration" }
        return add(FaultStep.Freeze(node, duration))
    }

    /** Starts [node] again, if it is not running. */
    fun restart(node: NodeRef) {
        steps += FaultStep.Restart(node)
    }

    /** Waits until there is a leader. */
    fun awaitLeader() {
        steps += FaultStep.AwaitLeader
    }

    /** Waits until [node], started again, hears the cluster again. */
    fun awaitCaughtUp(node: NodeRef) {
        steps += FaultStep.AwaitCaughtUp(node)
    }

    private fun add(step: FaultStep): NodeRef {
        steps += step
        return NodeRef.DoneTo(steps.lastIndex)
    }

    internal fun build(name: String): FaultPlan = FaultPlan(name, steps.toList())
}

/** Returns the fault plan [name] with the steps [block] writes. */
internal fun faults(name: String, block: FaultPlanBuilder.() -> Unit): FaultPlan = FaultPlanBuilder().apply(block).build(name)
