package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.model.MissingBreakdown
import io.github.dandidev.sshc.load.persona.botName
import io.github.dandidev.sshc.load.persona.chatScenario
import io.github.dandidev.sshc.load.script.Step
import io.github.dandidev.sshc.load.persona.crowd
import io.github.dandidev.sshc.load.persona.waves
import io.github.dandidev.sshc.withServer
import platform.posix._SC_CLK_TCK
import platform.posix.sysconf
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val ROWS_BEFORE_STOP = 3

// A valley of 8 s shows as empty in at least this many of the rows, one a second. Without a valley the bots still wait
// for the server to close the connection of their quit, about 2 s, before they join again.
private const val MIN_EMPTY_ROWS = 6
private val SETTLE = 2.seconds

// Long enough after the quits for the server to have given back what the bots took.
private val SETTLE_AFTER = 5.seconds

/** Whole load runs against the real server, shortened: the generator must reach the state it claims to measure. */
class LoadFunctionalTest {
    // The same room as the real run, only faster: within the server's limit of one message a second per user.
    private val config = LoadConfig(duration = 8.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER, minGap = 200.milliseconds, maxGap = 300.milliseconds)

    // The first line the bot [name] says in the chat of the config.
    private fun firstLineOf(name: String): String =
        chatScenario(config, Random(config.seed)).scripts.single { it.name == name }.steps.filterIsInstance<Step.Say>().first().text

    @Test
    fun `twenty bots chat while a person watches from 127_0_0_1 and every message reaches everyone present`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(config)) { server ->
            val person = server.connect("person")
            person.await("Welcome")
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = config,
                connect = { name, source, _ -> server.connect(name, source) },
                serverSampler = ClusterSampler.of(listOf(ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)))),
                generatorSampler = null,
                isStopRequested = { false },
                onRow = { rows += it },
            ).run()

            assertEquals(config.users, summary.joined, summary.toSummaryText())
            assertTrue(summary.isFinished)
            // Enough was said for a clean result to mean something: every bot that talks had a chance.
            assertTrue(summary.delivery.sent >= 20, summary.toSummaryText())
            // The bots leave one by one while the others talk: what was on its way to one leaving is no loss, only what is missing.
            assertEquals(0, summary.delivery.missing, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
            assertEquals(config.users, rows.maxOf { it.botsPresent })
            assertEquals(0, rows.last().botsPresent, "everyone has quit in the end")
            assertTrue(summary.resources?.isReleased == true, summary.toSummaryText())
            assertEquals(config.users, summary.presentAt.size, "when each bot became present")
            assertTrue(summary.presentAt.values.all { it <= summary.ranFor })
            assertEquals(MissingBreakdown.NONE, summary.missingBreakdown)
            val server = assertNotNull(rows.maxBy { it.botsPresent }.server)
            assertNotNull(server.cpuPercent)
            assertTrue(server.residentKib > 0)
            assertTrue(server.openFiles >= config.users, "open files ${server.openFiles}") // a socket for each bot
            assertTrue(server.threads >= 2, "threads ${server.threads}")
            assertNotNull(server.voluntarySwitchesPerSecond)
            person.await(firstLineOf(botName(0))) // the person sees the conversation, from the first line of the first talker
            person.awaitCount("left", times = config.users, timeout = 5.seconds) // and every bot leaving at the end
        }

    // A hundred bots joining within six seconds at one message every 50 ms: the tempo is within the server's limit
    // for a full room (0.8 a second for a talker), but at first few are present, and the first talkers would have to
    // write several a second, which the server refuses after its burst of eight.
    private val joiningFast = LoadConfig(
        users = 100, duration = 14.seconds, joinWindow = 6.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER, minGap = 50.milliseconds, maxGap = 50.milliseconds,
    )

    @Test
    fun `bots joining one after another are never made to write more than the server takes`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(joiningFast)) { server ->
            val summary = LoadRunner(
                config = joiningFast,
                connect = { name, source, _ -> server.connect(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            assertEquals(joiningFast.users, summary.joined, summary.toSummaryText())
            assertTrue(summary.delivery.sent >= 100, summary.toSummaryText()) // enough was said to mean something
            assertEquals(0, summary.delivery.missing, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
        }

    @Test
    fun `a stop request ends the run early and every bot still leaves`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(config)) { server ->
            val person = server.connect("person")
            person.await("Welcome")
            var rows = 0

            val summary = LoadRunner(
                config = config.copy(duration = 60.seconds),
                connect = { name, source, _ -> server.connect(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { rows >= ROWS_BEFORE_STOP },
                onRow = { rows++ },
            ).run()

            assertFalse(summary.isFinished)
            assertTrue(summary.ranFor < 15.seconds, summary.toSummaryText())
            assertTrue(summary.joined > 0, summary.toSummaryText())
            person.awaitCount("left", times = summary.joined, timeout = 5.seconds)
        }

    // Bots of every kind leave and come back by a quit. With `abrupt = 0.4`, crashes and resets in between, this fails in 7 of 10
    // runs: a bot that did nothing loses its connection just as another one resets or vanishes (see `SshChannelWriteTest`).
    private val churning = LoadConfig(
        users = 40, duration = 30.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 200.milliseconds, maxGap = 300.milliseconds, stay = 6.seconds, away = 1.seconds,
    )

    @Test
    fun `bots that leave and come back leave the run clean and the server gives back what they took`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(churning)) { server ->
            val summary = LoadRunner(
                config = churning,
                connect = { name, source, _ -> server.connectWithNewKey(name, source) }, // as the load generator does: each visit a person of its own
                serverSampler = ClusterSampler.of(listOf(ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)))),
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            val context = summary.toSummaryText() + "\nSERVERLOG\n" + server.logSoFar.lines().filter { " leave dropped, " in it || " leave connection lost" in it || " login " in it }.joinToString("\n")
            assertEquals(churning.users, summary.joined, context)
            assertTrue(summary.visits >= churning.users * 2, "most bots came back: $context")
            assertTrue(summary.delivery.sent >= 20, context)
            assertEquals(0, summary.delivery.missing, context)
            assertEquals(0, summary.delivery.duplicates, context)
            assertEquals(0, summary.lostConnections, context)
            assertTrue(summary.resources?.isReleased == true, context)
            assertTrue(summary.isClean, context)
        }

    // The same room, with a share of the leaves a crash or a reset: a bot that only waits must not lose its connection because
    // another one's connection ended (`SshChannelWriteTest`: a write fails the first session written twice).
    private val churningWithCrashes = churning.copy(abrupt = 0.4)

    @Test
    fun `bots that crash or reset beside the others do not take their connections with them`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(churningWithCrashes)) { server ->
            val summary = LoadRunner(
                config = churningWithCrashes,
                connect = { name, source, _ -> server.connectWithNewKey(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            val context = summary.toSummaryText() + "\nSERVERLOG\n" + server.logSoFar.lines().filter { " login " in it || " leave dropped, " in it }.joinToString("\n")
            assertEquals(churningWithCrashes.users, summary.joined, context)
            assertTrue(summary.visits >= churningWithCrashes.users * 2, "most bots came back: $context")
            assertTrue(summary.delivery.sent >= 20, context)
            assertEquals(0, summary.lostConnections, context) // only the crashes and resets that the script made, which are no losses
            assertEquals(0, summary.delivery.missing, context)
            assertEquals(0, summary.delivery.duplicates, context)
            assertTrue(summary.isClean, context)
        }

    // Thirty bots in two waves (a wave and its valley take 2 + 6 + 2 + 8 = 18 s, so 34 s hold two, the last with its
    // windows and 10 s) with an empty valley of 8 s between them.
    private val inTwoWaves = LoadConfig(
        users = 30, duration = 34.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 6.seconds, away = 8.seconds,
    )

    @Test
    fun `the waves scenario fills the room then empties it in the valley then fills it again and runs clean`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(inTwoWaves)) { server ->
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = inTwoWaves,
                connect = { name, source, _ -> server.connectWithNewKey(name, source) }, // each wave a person of its own, as the load generator does
                serverSampler = ClusterSampler.of(listOf(ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)))),
                generatorSampler = null,
                isStopRequested = { false },
                onRow = { rows += it },
                scenario = waves(inTwoWaves, Random(inTwoWaves.seed)),
            ).run()

            val present = rows.map { it.botsPresent }
            val firstPeak = present.indexOf(inTwoWaves.users)
            assertTrue(firstPeak >= 0, "the first wave filled the room: $present")
            val afterPeak = present.drop(firstPeak)
            val valleyStart = afterPeak.indexOf(0)
            val emptyRows = afterPeak.drop(valleyStart).takeWhile { it == 0 }.size
            assertTrue(valleyStart > 0 && emptyRows >= MIN_EMPTY_ROWS, "the room stayed empty for $emptyRows rows in the valley: $present")
            assertTrue(afterPeak.drop(valleyStart + emptyRows).contains(inTwoWaves.users), "the second wave filled it again: $present")
            assertEquals("waves", summary.scenario)
            assertEquals(inTwoWaves.users * 2, summary.visits, summary.toSummaryText())
            assertTrue(summary.delivery.sent >= 20, summary.toSummaryText())
            // The bots leave one by one while the others talk: what was on its way to one leaving is no loss, only what is missing.
            assertEquals(0, summary.delivery.missing, summary.toSummaryText())
            assertTrue(summary.resources?.isReleased == true, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
        }

    // Forty bots in a crowd of at most 15 at a time, for 90 s: it fills, a surge comes, it empties; a share of the leaves crash or reset.
    private val inACrowd = LoadConfig(
        users = 40, duration = 90.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 25.seconds, away = 3.seconds, abrupt = 0.3, maxPresent = 15,
    )

    @Test
    fun `a crowd that fills and empties with crashes among the leaves never has more present than the limit and runs clean`() =
        withServer(maxConnections = ServerFit.connectionLimitOf(inACrowd)) { server ->
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = inACrowd,
                connect = { name, source, _ -> server.connectWithNewKey(name, source) },
                serverSampler = ClusterSampler.of(listOf(ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)))),
                generatorSampler = null,
                isStopRequested = { false },
                onRow = { rows += it },
                scenario = crowd(inACrowd, Random(inACrowd.seed)),
            ).run()

            assertEquals("crowd", summary.scenario)
            assertEquals(inACrowd.users, summary.joined, summary.toSummaryText())
            assertTrue(rows.maxOf { it.botsPresent } <= inACrowd.maxPresent, "the most present ${rows.maxOf { it.botsPresent }}")
            assertTrue(rows.maxOf { it.botsPresent } >= inACrowd.maxPresent / 2, "the crowd was there: ${rows.maxOf { it.botsPresent }}")
            assertTrue(summary.visits > inACrowd.users, "bots came more than once: ${summary.visits} visits")
            assertTrue(summary.delivery.sent >= 20, summary.toSummaryText())
            assertEquals(0, summary.lostConnections, summary.toSummaryText())
            assertEquals(0, summary.delivery.missing, summary.toSummaryText())
            assertTrue(summary.resources?.isReleased == true, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
        }
}
