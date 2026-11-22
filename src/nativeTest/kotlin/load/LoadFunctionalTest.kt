package io.github.dandidev.sshc.load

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

// The server closes a quitting connection after its QUIT_GRACE of 2 s, so the wait after the quits must be longer.
private val SETTLE_AFTER = 5.seconds

/** Whole load runs against the real server, shortened: the generator must reach the state it claims to measure. */
class LoadFunctionalTest {
    // The same room as the real run, only faster: within the server's limit of one message a second per user.
    private val config = LoadConfig(duration = 8.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER, minGap = 200.milliseconds, maxGap = 300.milliseconds)

    @Test
    fun `twenty bots chat while a person watches from 127_0_0_1 and every message reaches everyone present`() =
        withServer(maxConnections = config.maxConnections) { server ->
            val person = server.connect("person")
            person.await("Welcome")
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = config,
                connect = { name, source -> server.connect(name, source) },
                serverSampler = ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)),
                generatorSampler = null,
                isStopRequested = { false },
                onRow = { rows += it },
            ).run()

            assertEquals(config.users, summary.joined, summary.toSummaryText())
            assertTrue(summary.isFinished)
            // Enough was said for a clean result to mean something: every bot that talks had a chance.
            assertTrue(summary.delivery.sent >= 20, summary.toSummaryText())
            assertEquals(summary.delivery.expected, summary.delivery.delivered, summary.toSummaryText())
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
            person.await(POEM_LINES[0]) // the person sees the conversation, from its first line
            person.awaitCount("left", times = config.users, timeout = 5.seconds) // and every bot leaving at the end
        }

    // Fifty bots, ten of them in five pairs that talk only to each other. Fast, within the server's limit of one
    // message a second per user: with fifty users no one writes more than about 0.6 a second.
    private val withPairs = LoadConfig(
        users = 50, privateShare = 0.2, duration = 14.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds,
    )

    @Test
    fun `bots in pairs talk privately and the others get the room`() =
        withServer(maxConnections = withPairs.maxConnections) { server ->
            val person = server.connect("person")
            person.await("Welcome")
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = withPairs,
                connect = { name, source -> server.connect(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = { rows += it },
            ).run()

            assertEquals(withPairs.users, summary.joined, summary.toSummaryText())
            // Enough was said, in the room and privately, for a clean result to mean something.
            assertTrue(summary.delivery.sent - summary.delivery.privateSent >= 20, summary.toSummaryText())
            assertTrue(summary.delivery.privateSent >= 3, summary.toSummaryText())
            assertEquals(summary.delivery.expected, summary.delivery.delivered, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
            val mostRooms = rows.maxOf { it.conversations } // the rooms close when the bots quit
            assertTrue(mostRooms in 1..withPairs.privates / 2, "$mostRooms conversations")
        }

    // A hundred bots joining within six seconds at one message every 50 ms: the tempo is within the server's limit
    // for a full room (0.8 a second for a talker), but at first few are present, and the first talkers would have to
    // write several a second, which the server refuses after its burst of eight.
    private val joiningFast = LoadConfig(
        users = 100, duration = 14.seconds, joinWindow = 6.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER, minGap = 50.milliseconds, maxGap = 50.milliseconds,
    )

    @Test
    fun `bots joining one after another are never made to write more than the server takes`() =
        withServer(maxConnections = joiningFast.maxConnections) { server ->
            val summary = LoadRunner(
                config = joiningFast,
                connect = { name, source -> server.connect(name, source) },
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
        withServer(maxConnections = config.maxConnections) { server ->
            val person = server.connect("person")
            person.await("Welcome")
            var rows = 0

            val summary = LoadRunner(
                config = config.copy(duration = 60.seconds),
                connect = { name, source -> server.connect(name, source) },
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

    // Fifty bots, twenty of them private, and a third of the occasional bots' messages are notes to them: the sender
    // goes into the other's room and back at once, and is not expected to hear the room while away.
    private val withNotes = LoadConfig(
        users = 50, privateShare = 0.4, notes = 0.3, duration = 14.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds,
    )

    @Test
    fun `the senders of notes come back and the room's messages still reach everyone`() =
        withServer(maxConnections = withNotes.maxConnections) { server ->
            val summary = LoadRunner(
                config = withNotes,
                connect = { name, source -> server.connect(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            assertEquals(withNotes.users, summary.joined, summary.toSummaryText())
            assertTrue(summary.delivery.privateSent >= 3, summary.toSummaryText()) // enough notes for a clean result to mean something
            assertTrue(summary.delivery.sent - summary.delivery.privateSent >= 20, summary.toSummaryText())
            assertEquals(summary.delivery.expected, summary.delivery.delivered, summary.toSummaryText())
            assertEquals(0, summary.delivery.duplicates, summary.toSummaryText()) // the history on coming back is not counted again
            assertTrue(summary.isClean, summary.toSummaryText())
        }

    // Nearly everyone is in a pair. At the end the bots quit; when one of a pair has quit, the room is closed and the
    // other is sent back to `#main` with its last messages, which must not be counted as anything it was to get.
    private val mostlyPairs = LoadConfig(
        users = 50, privateShare = 0.9, duration = 10.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds,
    )

    @Test
    fun `pairs quitting at the end leave the run clean`() =
        withServer(maxConnections = mostlyPairs.maxConnections) { server ->
            val summary = LoadRunner(
                config = mostlyPairs,
                connect = { name, source -> server.connect(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            assertEquals(mostlyPairs.users, summary.joined, summary.toSummaryText())
            assertTrue(summary.delivery.privateSent >= 10, summary.toSummaryText()) // enough was said in the pairs
            assertEquals(0, summary.delivery.duplicates, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
        }

    // Bots of every kind leave and come back by a quit. With `abrupt = 0.4`, crashes and resets in between, this fails in 7 of 10
    // runs: a bot that did nothing loses its connection just as another one resets or vanishes (see progress.md, the task about it).
    private val churning = LoadConfig(
        users = 40, privateShare = 0.2, notes = 0.3, duration = 30.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 200.milliseconds, maxGap = 300.milliseconds, stay = 6.seconds, away = 1.seconds, serverLostGrace = Duration.ZERO,
    )

    @Test
    fun `bots that leave and come back leave the run clean and the server gives back what they took`() =
        withServer(maxConnections = churning.maxConnections) { server ->
            val summary = LoadRunner(
                config = churning,
                connect = { name, source -> server.connectWithNewKey(name, source) }, // as the load generator does: each visit a person of its own
                serverSampler = ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)),
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            val context = summary.toSummaryText() + "\nSERVERLOG\n" + server.logSoFar.lines().filter { ";Drop;" in it || ";Lost;" in it }.joinToString("\n")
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
    // another one's connection ended (the cause is in progress.md: a write fails the first session written twice).
    private val churningWithCrashes = churning.copy(abrupt = 0.4)

    @Test
    fun `bots that crash or reset beside the others do not take their connections with them`() =
        withServer(maxConnections = churningWithCrashes.maxConnections) { server ->
            val summary = LoadRunner(
                config = churningWithCrashes,
                connect = { name, source -> server.connectWithNewKey(name, source) },
                serverSampler = null,
                generatorSampler = null,
                isStopRequested = { false },
                onRow = {},
            ).run()

            val context = summary.toSummaryText() + "\nSERVERLOG\n" + server.logSoFar.lines().filter { ";Drop;" in it }.joinToString("\n")
            assertEquals(churningWithCrashes.users, summary.joined, context)
            assertTrue(summary.visits >= churningWithCrashes.users * 2, "most bots came back: $context")
            assertTrue(summary.delivery.sent >= 20, context)
            assertEquals(0, summary.lostConnections, context) // only the crashes and resets that the script made, which are no losses
            assertEquals(0, summary.delivery.missing, context)
            assertEquals(0, summary.delivery.duplicates, context)
            assertTrue(summary.isClean, context)
        }

    // Thirty bots in two waves (a wave and its valley take 16 s, so 30 s hold two) with an empty valley of 8 s between them, far longer than the server's quit grace of 2 s.
    private val inTwoWaves = LoadConfig(
        users = 30, duration = 30.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 6.seconds, away = 8.seconds,
    )

    @Test
    fun `the waves scenario fills the room then empties it in the valley then fills it again and runs clean`() =
        withServer(maxConnections = inTwoWaves.maxConnections) { server ->
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = inTwoWaves,
                connect = { name, source -> server.connectWithNewKey(name, source) }, // each wave a person of its own, as the load generator does
                serverSampler = ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)),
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
            assertEquals(summary.delivery.expected, summary.delivery.delivered, summary.toSummaryText())
            assertTrue(summary.resources?.isReleased == true, summary.toSummaryText())
            assertTrue(summary.isClean, summary.toSummaryText())
        }

    // Forty bots in a crowd of at most 15 at a time, for 90 s: it fills, a surge comes, it empties; a share of the leaves crash or reset.
    private val inACrowd = LoadConfig(
        users = 40, duration = 90.seconds, joinWindow = 2.seconds, settleBefore = SETTLE, settleAfter = SETTLE_AFTER,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 25.seconds, away = 3.seconds, abrupt = 0.3, maxPresent = 15, serverLostGrace = Duration.ZERO,
    )

    @Test
    fun `a crowd that fills and empties with crashes among the leaves never has more present than the limit and runs clean`() =
        withServer(maxConnections = inACrowd.maxConnections) { server ->
            val rows = mutableListOf<StatusRow>()

            val summary = LoadRunner(
                config = inACrowd,
                connect = { name, source -> server.connectWithNewKey(name, source) },
                serverSampler = ProcessSampler(server.pid, sysconf(_SC_CLK_TCK)),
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
