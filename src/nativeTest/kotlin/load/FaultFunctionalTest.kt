@file:OptIn(ObsoleteWorkersApi::class, ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.SERVER_BINARY
import io.github.dandidev.sshc.TestClient
import io.github.dandidev.sshc.cluster.temporaryDirectory
import io.github.dandidev.sshc.exportPrivateKey
import io.github.dandidev.sshc.findFreePort
import io.github.dandidev.sshc.generateKey
import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.fault.FAULT_EVENTS_FILE
import io.github.dandidev.sshc.load.fault.FaultEvent
import io.github.dandidev.sshc.load.fault.FaultFollower
import io.github.dandidev.sshc.load.fault.FaultPlan
import io.github.dandidev.sshc.load.fault.FaultRunner
import io.github.dandidev.sshc.load.fault.NodeProcess
import io.github.dandidev.sshc.load.fault.faults
import io.github.dandidev.sshc.load.fault.monotonicNow
import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_key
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

private const val BOTS = 6
private const val BOTS_PER_NODE = BOTS / NODES

// The room's last messages, which whoever joins is shown.
private const val HISTORY_MESSAGES = 20
private const val END_OF_HISTORY = "that was the history"
private val BOT_MESSAGE = Regex("bot-\\d+: .*")
private val STYLE = Regex("\u001b\\[[0-9;]*m")

/**
 * A few bots on a real cluster of three, two on each node, while the fault program's runner does one kind of fault to one
 * node: the node's own bots lose their connections and come back, or nothing is lost, and no message comes twice or out
 * of order. Afterwards whoever joins is shown the same last messages on every node.
 */
class FaultFunctionalTest {
    private val config = LoadConfig(
        users = BOTS, duration = 40.seconds, joinWindow = 2.seconds, settleBefore = 2.seconds, settleAfter = 2.seconds,
        minGap = 300.milliseconds, maxGap = 500.milliseconds,
    )

    // Every fault comes 10 s after the bots are in, so that each node has bots that have already talked.
    private val calm = config.settleBefore + config.joinWindow + 10.seconds

    @Test
    fun `a killed leader loses its own bots which come back and the others lose nothing`() {
        val summary = runWith(faults("leader killed") {
            wait(calm)
            val killed = kill(leader)
            awaitLeader()
            wait(5.seconds)
            restart(killed)
            awaitCaughtUp(killed)
        })
        summary.assertNodeLost("kill")
    }

    @Test
    fun `a killed follower loses its own bots which come back and the others lose nothing`() {
        val summary = runWith(faults("follower killed") {
            wait(calm)
            val killed = kill(follower)
            wait(5.seconds)
            restart(killed)
            awaitCaughtUp(killed)
        })
        summary.assertNodeLost("kill")
    }

    @Test
    fun `a stopped follower sends its own bots away which come back and the others lose nothing`() {
        val summary = runWith(faults("follower stopped") {
            wait(calm)
            val stopped = stop(follower)
            wait(5.seconds)
            restart(stopped)
            awaitCaughtUp(stopped)
        })
        summary.assertNodeLost("stop")
    }

    @Test
    fun `a follower frozen for less than the silence loses nothing`() {
        val summary = runWith(faults("short freeze") {
            wait(calm)
            freeze(follower, 5.seconds)
        })
        val context = summary.toSummaryText()
        assertEquals(listOf("freeze 5 s"), summary.faults.map { it.what }, context)
        assertEquals(0, summary.lostConnections, context)
        assertTrue(summary.isClean, context)
    }

    @Test
    fun `a follower frozen for longer than the silence loses its own bots which come back`() {
        val summary = runWith(faults("long freeze") {
            wait(calm)
            val frozen = freeze(follower, 15.seconds)
            restart(frozen)
            awaitCaughtUp(frozen)
        })
        summary.assertNodeLost("freeze 15 s")
    }

    // The one fault was [what], judged as expected, and it did reach the node's bots.
    private fun RunSummary.assertNodeLost(what: String) {
        val context = toSummaryText()
        assertEquals(listOf(what), faults.map { it.what }, context)
        assertTrue(faults.single().isPassed, context)
        // A verdict that found no bot on the node would pass too, having judged nothing.
        assertTrue(faults.single().detail.startsWith("$BOTS_PER_NODE bots on it"), context)
        assertTrue(lostConnections >= BOTS_PER_NODE, "the node's bots lost their connections: $context")
        assertTrue(isClean, context)
    }

    private fun runWith(plan: FaultPlan): RunSummary {
        val directory = temporaryDirectory()
        val ports = List(NODES) { findFreePort() }
        val links = List(NODES) { findFreePort() }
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

            assertSameHistoryEverywhere(ports, hostKey)
            return summary
        } finally {
            isOver.value = 1
            while (stage.value != 2) platform.posix.usleep(50_000u)
            worker.requestTermination().result
            system("rm -rf '$directory'")
        }
    }

    // A reader joins on each node, then someone says a last line: what each was shown before it must be the same.
    private fun assertSameHistoryEverywhere(ports: List<Int>, hostKey: ssh_key) {
        fun join(port: Int, name: String) = TestClient(port, name, "127.0.0.1", generateKey(), hostKey).also { it.login(); it.await("Welcome") }
        val readers = ports.mapIndexed { index, port -> join(port, "reader-${index + 1}") }
        val speaker = join(ports.first(), "speaker")
        speaker.send("$END_OF_HISTORY\n")
        val histories = readers.map { reader ->
            reader.await(END_OF_HISTORY).replace(STYLE, "").lines().mapNotNull { BOT_MESSAGE.find(it)?.value?.trimEnd() }
        }
        assertEquals(HISTORY_MESSAGES, histories.first().size, "node 1 showed ${histories.first()}")
        histories.forEachIndexed { index, history -> assertEquals(histories.first(), history, "node ${index + 1} shows another history than node 1") }
        (readers + speaker).forEach { it.close() }
    }

    private fun writeText(path: String, text: String) {
        val file = checkNotNull(fopen(path, "w")) { "can't write $path" }
        fputs(text, file)
        fclose(file)
    }
}
