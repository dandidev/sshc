@file:OptIn(ObsoleteWorkersApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.SERVER_BINARY
import io.github.dandidev.sshc.TestClient
import io.github.dandidev.sshc.cluster.freePort
import io.github.dandidev.sshc.cluster.temporaryDirectory
import io.github.dandidev.sshc.exportPrivateKey
import io.github.dandidev.sshc.generateKey
import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.fault.FAULT_EVENTS_FILE
import io.github.dandidev.sshc.load.fault.FaultEvent
import io.github.dandidev.sshc.load.fault.FaultFollower
import io.github.dandidev.sshc.load.fault.FaultRunner
import io.github.dandidev.sshc.load.fault.NodeProcess
import io.github.dandidev.sshc.load.fault.faults
import io.github.dandidev.sshc.load.fault.monotonicNow
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.system
import kotlin.concurrent.AtomicInt
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val NODES = 3
private const val CLUSTER_KEY_BYTES = 32

/**
 * A load run on a real cluster of three while the fault program's runner kills the leader and starts it again: the
 * whole chain, from the faults to their verdict, on the server under test.
 */
class FaultFunctionalTest {
    // Twelve bots for 40 s; the leader is killed 10 s after they are in, and is back 5 s after a new one is elected.
    private val config = LoadConfig(
        users = 12, duration = 40.seconds, joinWindow = 2.seconds, settleBefore = 2.seconds, settleAfter = 2.seconds,
        minGap = 300.milliseconds, maxGap = 500.milliseconds,
    )
    private val plan = faults("leader killed") {
        wait(config.settleBefore + config.joinWindow + 10.seconds)
        val killed = kill(leader)
        awaitLeader()
        wait(5.seconds)
        restart(killed)
        awaitCaughtUp(killed)
    }

    @Test
    fun `a leader killed while the bots chat loses its own bots which come back and the others lose nothing`() {
        val directory = temporaryDirectory()
        val ports = List(NODES) { freePort() }
        val links = List(NODES) { freePort() }
        val hostKey = generateKey()
        exportPrivateKey(hostKey, "$directory/hostkey")
        writeText("$directory/key", "k".repeat(CLUSTER_KEY_BYTES))
        val commands = (1..NODES).map { node ->
            val peers = (1..NODES).filter { it != node }.joinToString("\n") { "peer.$it=127.0.0.1:${links[it - 1]}" }
            writeText("$directory/node$node.conf", "node=$node\nlisten=127.0.0.1:${links[node - 1]}\n$peers\nkey-file=$directory/key\nlog-dir=$directory/raft$node\n")
            listOf(SERVER_BINARY, "${ports[node - 1]}", "$directory/hostkey", "100", "--cluster", "$directory/node$node.conf")
        }
        // The fault runner on a thread of its own, as the fault program is a process of its own: 1 once the nodes listen,
        // 2 when it has stopped them.
        val stage = AtomicInt(0)
        val isOver = AtomicInt(0)
        val worker = Worker.start()
        worker.executeAfter(0L) {
            val events = checkNotNull(fopen("$directory/$FAULT_EVENTS_FILE", "a"))
            val nodes = commands.mapIndexed { index, command -> NodeProcess(index + 1, command, "$directory/node${index + 1}.log") }
            val runner = FaultRunner(nodes, onEvent = { fputs(it.toLine() + "\n", events); fflush(events) }, isStopRequested = { isOver.value == 1 })
            try {
                runner.startAll()
                stage.value = 1
                runner.run(plan)
                runner.watchUntil { false }
            } finally {
                runner.stopAll()
                fclose(events)
                stage.value = 2
            }
        }
        try {
            while (stage.value == 0) platform.posix.usleep(50_000u)
            val follower = FaultFollower(directory)
            val faultEvents = mutableListOf<FaultEvent>()
            val runStart = monotonicNow()
            val summary = LoadRunner(
                config = config,
                connect = { name, source, login ->
                    val node = (name.removePrefix("bot-").toInt() + login) % NODES
                    TestClient(ports[node], name, source, generateKey(), hostKey).also { it.login() }
                },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = { faultEvents += follower.takeNew().map { it.copy(at = it.at - runStart) } },
                nodeOf = { number, login -> (number + login) % NODES + 1 },
                faultEvents = { faultEvents },
            ).run()

            val context = summary.toSummaryText()
            assertEquals(1, summary.faults.size, context)
            assertEquals("kill", summary.faults.single().what, context)
            assertTrue(summary.faults.single().isPassed, context)
            assertTrue(summary.lostConnections >= config.users / NODES, "the killed leader's bots lost their connections: $context")
            assertTrue(summary.isClean, context)
        } finally {
            isOver.value = 1
            while (stage.value != 2) platform.posix.usleep(50_000u)
            worker.requestTermination().result
            system("rm -rf '$directory'")
        }
    }

    private fun writeText(path: String, text: String) {
        val file = checkNotNull(fopen(path, "w")) { "can't write $path" }
        fputs(text, file)
        fclose(file)
    }
}
