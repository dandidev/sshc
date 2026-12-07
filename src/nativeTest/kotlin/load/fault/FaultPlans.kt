package io.github.dandidev.sshc.load.fault

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// How long a node stays down, and how long the cluster runs calmly between two faults, so that each shows on its own.
private val DOWN = 30.seconds
private val CALM = 1.minutes

/** The faults of every kind, one after the other with calm between them, on a cluster of three. */
private val ALL_CASES = faults("all-cases") {
    wait(CALM)
    val killedLeader = kill(leader)
    awaitLeader()
    wait(DOWN)
    restart(killedLeader)
    awaitCaughtUp(killedLeader)
    wait(CALM)
    val killedFollower = kill(follower)
    wait(DOWN)
    restart(killedFollower)
    awaitCaughtUp(killedFollower)
    wait(CALM)
    val stopped = stop(follower)
    wait(DOWN)
    restart(stopped)
    awaitCaughtUp(stopped)
    wait(CALM)
    freeze(follower, 5.seconds)
    wait(CALM)
    val frozen = freeze(follower, 15.seconds)
    restart(frozen)
    awaitCaughtUp(frozen)
    wait(CALM)
}

/** One kill of the leader and its restart, the shortest plan that shows a fault, for a quick look. */
private val LEADER_KILL = faults("leader-kill") {
    wait(20.seconds)
    val killed = kill(leader)
    awaitLeader()
    wait(10.seconds)
    restart(killed)
    awaitCaughtUp(killed)
    wait(20.seconds)
}

/** The fault plans a run can be asked for by name; a new plan is a new entry. */
internal val FAULT_PLANS: Map<String, FaultPlan> = listOf(ALL_CASES, LEADER_KILL).associateBy { it.name }
