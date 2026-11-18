@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.TestClient
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import platform.posix.POLLIN
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.usleep
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val POLL_WAIT_MS = 10
private const val SECONDS_IN_A_MINUTE = 60
private val DRAIN = 5.seconds
private val QUIT_WAIT = 3.seconds // the server closes a quitting connection after its QUIT_GRACE of 2 s
private val JOIN_WAIT_STEP = 100.milliseconds
private val ROW_STEP = 1.seconds

// What each of a pair says to open their room, the same for both: the server shows the room's lines to someone who
// goes in, so these are known and not counted.
private const val OPENING_LINE = "hello"

// What a note says: the sender is shown it as the room's history when it goes in, so it is known and not counted.
private const val NOTE_LINE = "note"

/** What came of one login, on its way from the connecting thread to the chat thread. */
private sealed interface LoginOutcome {
    data class Joined(val bot: Int, val connection: TestClient) : LoginOutcome
    data class Failed(val reason: String) : LoginOutcome
}

/**
 * Runs one load run: lets the bots join, keeps the conversation going, measures it, and ends it.
 *
 * A login blocks, so it gets a thread of its own: waiting for one on the chat thread would hold up
 * everyone's messages, and that would look like the server's latency. A bot that has logged in moves over
 * through a queue that the number of bots bounds, and from then on only the chat thread touches it.
 *
 * @param connect logs in the bot of the given number and returns its client. The caller owns what it returns.
 * @param serverSampler measures the server process, if it can be read.
 * @param generatorSampler measures this process.
 * @param isStopRequested says whether someone asked to stop the run early.
 * @param onRow receives a row for each second of the run.
 */
internal class LoadRunner(
    private val config: LoadConfig,
    private val connect: (Int) -> TestClient,
    private val serverSampler: ProcessSampler?,
    private val generatorSampler: ProcessSampler?,
    private val isStopRequested: () -> Boolean,
    private val onRow: (StatusRow) -> Unit,
) {
    private val startedAt = TimeSource.Monotonic.markNow()
    private val scenario = ChatScenario(config, Random(config.seed))
    private val outcomes = Channel<LoginOutcome>(Channel.UNLIMITED)
    private val stopConnecting = AtomicBoolean(false)
    private val clients = mutableListOf<LoadClient>()
    private val ledger = DeliveryLedger(config.users)
    private val latency = LatencyHistogram()
    // The last minute, one slot a second: what the live line shows.
    private val minuteLatency = List(SECONDS_IN_A_MINUTE) { LatencyHistogram() }
    private val minuteSent = IntArray(SECONDS_IN_A_MINUTE)

    private val presentAt = mutableMapOf<Int, Duration>()
    // When each bot wrote last: the server takes a steady message a second from one user after a burst, and at first
    // few bots are present, so without this the first ones would be made to write more than that.
    private val lastWroteAt = mutableMapOf<Int, Duration>()
    private var failedLogins = 0
    private var firstLoginFailure: String? = null
    private var sequence = 0
    // The pairs whose room is open, each by its lower bot number: from then on both are in it, and out of the room.
    private val openedPairs = mutableSetOf<Int>()
    // The bots that wrote a note and have not yet seen that they are back in the room: nothing said there is expected
    // at them, and they say nothing.
    private val away = mutableSetOf<Int>()
    // Whom each bot has written notes to, within the number of rooms the server allows.
    private val noteTargets = mutableMapOf<Int, MutableSet<Int>>()
    private var nextMessageAt = Duration.ZERO
    private var second = 0
    // The server before the bots came, and in the end after they quit, for the check of what it gave back.
    private var serverBefore: ProcessSample? = null
    private var serverAfter: ProcessSample? = null
    private var isSettlingAfter = false

    /** Runs to the end, or until a stop is requested, and returns what it found. */
    fun run(): RunSummary {
        val connector = newSingleThreadContext("connector")
        val connecting = CoroutineScope(connector).launch { connectAll() }

        var drainUntil: Duration? = null
        var isFinished = false
        while (true) {
            takeOutcomes()
            if (drainUntil == null && (clock() >= chatEnd || isStopRequested())) {
                isFinished = clock() >= chatEnd
                drainUntil = clock() + DRAIN
                stopConnecting.store(true)
            }
            receiveFromReadable()
            if (drainUntil == null) speakIfDue()
            if (clock() >= ROW_STEP * (second + 1)) emitRow()
            if (drainUntil != null && (ledger.isSettled || clock() >= drainUntil)) break
        }
        val ranFor = clock()
        runBlocking { connecting.join() }
        connector.close()
        takeOutcomes()
        val lostConnections = clients.count { !it.isConnected }
        quitAll()
        if (isFinished) settleAfterQuits()
        return RunSummary(
            config = config,
            joined = clients.size,
            failedLogins = failedLogins,
            firstLoginFailure = firstLoginFailure,
            lostConnections = lostConnections,
            delivery = ledger.stats(),
            latency = latency.summarize(),
            ranFor = ranFor,
            isFinished = isFinished,
            missingBreakdown = ledger.missingBreakdown(),
            presentAt = presentAt.toMap(),
            extraSamples = ledger.extraSamples(),
            resources = resourceCheckOrNull(),
        )
    }

    private val chatEnd: Duration get() = config.settleBefore + config.duration

    // Each bot joins at its own random moment, in the order of those moments.
    private fun connectAll() {
        val joinTimes = scenario.joinTimes()
        for (bot in joinTimes.indices.sortedBy { joinTimes[it] }) {
            while (!stopConnecting.load() && clock() < joinTimes[bot]) {
                usleep(minOf(joinTimes[bot] - clock(), JOIN_WAIT_STEP).inWholeMicroseconds.coerceAtLeast(0).toUInt())
            }
            if (stopConnecting.load()) break
            val outcome = try {
                LoginOutcome.Joined(bot, connect(bot))
            } catch (e: IllegalStateException) {
                LoginOutcome.Failed(e.message.orEmpty())
            }
            outcomes.trySend(outcome)
        }
        outcomes.close()
    }

    private fun takeOutcomes() {
        while (true) {
            when (val outcome = outcomes.tryReceive().getOrNull() ?: return) {
                is LoginOutcome.Joined -> LoadClient(outcome.bot, outcome.connection).also {
                    clients += it
                    receiveFrom(it) // the login may have left output in libssh, and no socket event would tell about it
                }
                is LoginOutcome.Failed -> {
                    failedLogins++
                    if (firstLoginFailure == null) firstLoginFailure = outcome.reason
                }
            }
        }
    }

    private fun speakIfDue() {
        if (clock() < nextMessageAt) return
        val present = clients.filter { it.isPresent && it.number !in away }
        val speaker = scenario.nextSpeakerOrNull(present.map { it.number }, canSpeak = ::mayWrite) ?: return
        val client = present.first { it.number == speaker }
        val partner = config.partnerOf(speaker)?.let { number -> present.first { it.number == number } }
        val noteTarget = noteTargetOrNull(client, present)
        when {
            noteTarget != null -> writeNote(client, noteTarget)
            partner == null -> speakInRoom(client, present)
            else -> speakPrivately(client, partner)
        }
        nextMessageAt = clock() + scenario.nextGap()
        receiveFrom(client) // writing runs libssh's poll, which may have taken in output without a socket event
        partner?.let(::receiveFrom)
    }

    private fun noteTargetOrNull(client: LoadClient, present: List<LoadClient>): LoadClient? {
        if (config.roleOf(client.number) != Role.OCCASIONAL || !scenario.isNextNote()) return null
        val target = scenario.noteTargetOrNull(present.map { it.number }, noteTargets[client.number].orEmpty()) ?: return null
        return present.first { it.number == target }
    }

    // A note takes the sender into the target's room, so it asks to go back at once; until the server says it is back,
    // the room's messages are not expected at it.
    private fun writeNote(client: LoadClient, target: LoadClient) {
        client.sayPrivately(target.nick!!, NOTE_LINE)
        client.goToMain()
        ledger.recordNoteSent(client.number, target.number)
        noteTargets.getOrPut(client.number) { mutableSetOf() } += target.number
        away += client.number
        noteWrote(client.number)
        minuteSent[second % SECONDS_IN_A_MINUTE]++
    }

    // Whoever is in a private room is not in the room, and doesn't get what is said in it.
    private fun speakInRoom(client: LoadClient, present: List<LoadClient>) {
        val recipients = present.filterNot { isInPrivateRoom(it.number) }.mapTo(mutableSetOf()) { it.number } - client.number
        val text = nextLine()
        ledger.recordSent(sequence++, client.number, text, clock(), recipients)
        client.say(text)
        noteWrote(client.number)
        minuteSent[second % SECONDS_IN_A_MINUTE]++
    }

    // The first turn of a pair opens their room; after that each message is expected at the partner, as text.
    private fun speakPrivately(client: LoadClient, partner: LoadClient) {
        val pair = minOf(client.number, partner.number)
        if (pair !in openedPairs) {
            // The opening line and a room message from another connection may be taken in either order, and a bot that
            // has left the room before the message comes would look like a loss: so it opens when nothing is on its way.
            if (ledger.hasOutstandingFor(client.number) || ledger.hasOutstandingFor(partner.number)) return
            client.sayPrivately(partner.nick!!, OPENING_LINE)
            partner.sayPrivately(client.nick!!, OPENING_LINE)
            noteWrote(client.number)
            noteWrote(partner.number)
            openedPairs += pair
            return
        }
        val text = nextLine()
        ledger.recordSent(sequence++, client.number, text, clock(), setOf(partner.number), isPrivate = true)
        client.sayPrivately(partner.nick!!, text)
        noteWrote(client.number)
        minuteSent[second % SECONDS_IN_A_MINUTE]++
    }

    private fun mayWrite(bot: Int) = lastWroteAt[bot]?.let { clock() - it >= MIN_WRITE_INTERVAL } ?: true

    private fun noteWrote(bot: Int) {
        lastWroteAt[bot] = clock()
    }

    private fun nextLine() = POEM_LINES[sequence % POEM_LINES.size]

    private fun isInPrivateRoom(bot: Int) = config.partnerOf(bot)?.let { minOf(bot, it) in openedPairs } == true

    private fun receiveFromReadable(handle: (LoadClient) -> Unit = ::receiveFrom) {
        val waiting = clients.filter { it.isConnected }
        val readable = memScoped {
            val fds = allocArray<pollfd>(waiting.size)
            waiting.forEachIndexed { i, client ->
                fds[i].fd = client.socketFd
                fds[i].events = POLLIN.toShort()
            }
            poll(fds, waiting.size.toULong(), POLL_WAIT_MS)
            waiting.filterIndexed { i, _ -> fds[i].revents.toInt() != 0 }
        }
        readable.forEach(handle)
    }

    // What arrives while the bots quit is no longer the chat's: when one of a pair has quit its room is closed, and the
    // other is sent back to the room with its last messages, which the ledger would count again.
    private fun discardLines(client: LoadClient) = client.receiveAvailable {}

    private fun receiveFrom(client: LoadClient) {
        client.receiveAvailable { line ->
            if (isRefusalNotice(line)) {
                ledger.recordRefused(client.number)
                return@receiveAvailable
            }
            if (isBackInMainNotice(line)) {
                if (away.remove(client.number)) ledger.recordBackInMain(client.number)
                return@receiveAvailable
            }
            noteWriterOrNull(line)?.let { nick ->
                clients.firstOrNull { it.nick == nick }?.let { ledger.recordNoteReceived(client.number, it.number) }
                return@receiveAvailable
            }
            val spoken = spokenLineOrNull(line) ?: return@receiveAvailable
            if (spoken.text == OPENING_LINE || spoken.text == NOTE_LINE) return@receiveAvailable // the opening lines, or the room's history of them
            val sender = clients.firstOrNull { it.nick == spoken.nick }?.number ?: return@receiveAvailable // a person
            ledger.recordReceived(client.number, sender, spoken.text, clock(), spoken.isPrivate)?.let {
                latency.record(it)
                minuteLatency[second % SECONDS_IN_A_MINUTE].record(it)
            }
        }
        if (client.isPresent) presentAt.getOrPut(client.number) { clock() } // the first time it is seen as present
    }

    private fun emitRow() {
        val lastMinute = LatencyHistogram().apply { minuteLatency.forEach(::addAll) }
        val now = clock()
        val server = serverSampler?.sampleOrNull(now)
        if (now <= config.settleBefore) serverBefore = server ?: serverBefore
        if (isSettlingAfter) serverAfter = server ?: serverAfter
        onRow(
            StatusRow(
                second = ++second,
                botsPresent = clients.count { it.isPresent },
                bots = config.users,
                messages = sequence.toLong(),
                messagesPerMinute = minuteSent.sum(),
                latency = lastMinute.summarize(),
                server = server,
                generator = generatorSampler?.sampleOrNull(now),
                conversations = openedPairs.size,
            ),
        )
        minuteSent[second % SECONDS_IN_A_MINUTE] = 0
        minuteLatency[second % SECONDS_IN_A_MINUTE].reset()
    }

    // Every bot leaves as a user would, and the server closes each connection; one that doesn't is left behind.
    private fun quitAll() {
        clients.filter { it.isConnected }.forEach { it.quit() }
        val deadline = clock() + QUIT_WAIT
        while (clients.any { it.isConnected } && clock() < deadline) receiveFromReadable(::discardLines)
    }

    // The server runs on with no bots, and the rows go on, so that the report shows it settle.
    private fun settleAfterQuits() {
        isSettlingAfter = true
        val until = clock() + config.settleAfter
        while (clock() < until && !isStopRequested()) {
            if (clock() >= ROW_STEP * (second + 1)) emitRow()
            usleep(POLL_WAIT_MS.milliseconds.inWholeMicroseconds.toUInt())
        }
    }

    private fun resourceCheckOrNull(): ResourceCheck? {
        val before = serverBefore ?: return null
        val after = serverAfter ?: return null
        return ResourceCheck(before, after)
    }

    private fun clock(): Duration = startedAt.elapsedNow()
}
