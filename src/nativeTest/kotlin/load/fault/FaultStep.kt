package io.github.dandidev.sshc.load.fault

import kotlin.time.Duration

/** The node a step of a fault plan is done to, which the run finds when the step comes. */
internal sealed interface NodeRef {
    /** The node that is the leader now. */
    data object Leader : NodeRef

    /** A running node that is not the leader. */
    data object Follower : NodeRef

    /** The node numbered [number], from 1. */
    data class Numbered(val number: Int) : NodeRef

    /** The node that the step numbered [step] of the plan, from 0, was done to. */
    data class DoneTo(val step: Int) : NodeRef
}

/** One step of a fault plan: what is done to the nodes, or waited for, while the bots chat. */
internal sealed interface FaultStep {
    /** Does nothing for [duration]. */
    data class Wait(val duration: Duration) : FaultStep

    /** Kills [node] at once, as a crash does: SIGKILL. */
    data class Kill(val node: NodeRef) : FaultStep

    /** Asks [node] to stop, as an operator does: SIGTERM, and waits until it has. */
    data class Stop(val node: NodeRef) : FaultStep

    /** Freezes [node] for [duration], as a machine that hangs: SIGSTOP, and SIGCONT after it. */
    data class Freeze(val node: NodeRef, val duration: Duration) : FaultStep

    /** Starts [node] again, if it is not running, on the same Raft log. */
    data class Restart(val node: NodeRef) : FaultStep

    /** Waits until a running node tells that it is the leader. */
    data object AwaitLeader : FaultStep

    /** Waits until [node], started again, tells the leader it knows: it hears the cluster again. */
    data class AwaitCaughtUp(val node: NodeRef) : FaultStep
}
