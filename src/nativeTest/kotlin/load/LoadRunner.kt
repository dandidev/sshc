@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.MIN_WRITE_INTERVAL
import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.config.botSourceOf
import io.github.dandidev.sshc.load.model.DeliveryLedger
import io.github.dandidev.sshc.TestClient
import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.client.QUIT_WAIT
import io.github.dandidev.sshc.load.client.SimulatedClient
import io.github.dandidev.sshc.load.client.WritePacer
import io.github.dandidev.sshc.load.model.Expectations
import io.github.dandidev.sshc.load.fault.FaultEvent
import io.github.dandidev.sshc.load.fault.faultVerdictsOf
import io.github.dandidev.sshc.load.fault.monotonicNow
import io.github.dandidev.sshc.load.persona.chatScenario
import io.github.dandidev.sshc.load.script.Scenario
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.POLLIN
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.usleep
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val POLL_WAIT_MS = 10
private val ROW_STEP = 1.seconds

// How long after the end of the chat the bots wait for messages still on their way before they quit.
private val DRAIN = 5.seconds

/**
 * Runs one load run: plays the clients of a [scenario] against the server, measures it, and ends it. It is the clock
 * and the loop and nothing else: each client's script is stepped by a [SimulatedClient], the logins are done by the
 * [Connector] on a thread of its own, and what should arrive is worked out by the [Expectations]. Run once.
 *
 * [connect] logs in the client of the given name from the given source address, for the how-manieth time the login
 * number says, from 0, and returns its connection. The caller owns what it returns.
 * [serverSampler] measures the server, which is one process or the nodes of a cluster, if they can be read.
 * [generatorSampler] measures this process.
 * [isStopRequested] says whether someone asked to stop the run early.
 * [onRow] receives a row for each second of the run.
 * [scenario] holds the clients and what each does; the clients are numbered in its order.
 * [nodeOf] says which node, from 1, the given client's given login, from 0, went to.
 * [faultEvents] returns what the fault program did to the nodes, on the machine's monotonic clock as that program told it;
 * the run puts them on its own clock, so that they and what the bots saw are timed from one start, and judges them at its end.
 */
internal class LoadRunner(
    private val config: LoadConfig,
    connect: (name: String, source: String, login: Int) -> TestClient,
    private val serverSampler: ClusterSampler?,
    private val generatorSampler: ProcessSampler?,
    private val isStopRequested: () -> Boolean,
    private val onRow: (StatusRow) -> Unit,
    scenario: Scenario = chatScenario(config, Random(config.seed)),
    private val nodeOf: (number: Int, login: Int) -> Int = { _, _ -> 1 },
    private val faultEvents: () -> List<FaultEvent> = { emptyList() },
) {
    private val startedAt = monotonicNow()
    private val scenarioName = scenario.name
    private val names = scenario.scripts.map { it.name }
    private val numberOf = names.withIndex().associate { it.value to it.index }
    private val connector = Connector(connect)
    private val ledger = DeliveryLedger(names.size)
    private val expectations = Expectations(
        names, nickOf = { loadClients[numberOf.getValue(it)]?.nick }, ledger = ledger, clock = ::clock,
    )
    private val simulated = scenario.scripts.mapIndexed { number, script ->
        SimulatedClient(
            script,
            WritePacer(MIN_WRITE_INTERVAL),
            requestLogin = { login -> connector.request(script.name, botSourceOf(number), login) },
            onEvent = ::onClientEvent,
            mayQuit = ::mayQuit,
        )
    }

    private val loadClients = arrayOfNulls<LoadClient>(names.size) // the connection each client has now
    private val nodeOfClient = IntArray(names.size) { 1 } // the node of each client's connection
    private val openedClients = mutableListOf<LoadClient>() // every connection that was opened, to close those still open
    private val touched = mutableSetOf<Int>() // the clients that did something since their output was last read
    private val tally = RunTally()
    private var second = 0
    // The server before the bots came, and in the end after they quit, for the check of what it gave back.
    private var serverBefore: ProcessSample? = null
    private var serverAfter: ProcessSample? = null
    private var isSettlingAfter = false

    /** Runs until every client has done its script, or until a stop is requested, and returns what it found. */
    fun run(): RunSummary {
        var isFinished = true
        while (simulated.any { !it.isDone }) {
            if (isStopRequested()) {
                isFinished = false
                break
            }
            val now = clock()
            takeOutcomes()
            receiveFromReadable()
            for (client in simulated) if (!client.isDone) client.advance(now)
            receiveFromTouched()
            if (clock() >= ROW_STEP * (second + 1)) emitRow()
        }
        val ranFor = clock()
        connector.close()
        takeOutcomes() // a login that finished meanwhile
        if (!isFinished) quitAll()
        if (isFinished) settleAfterQuits()
        openedClients.filter { it.isConnected }.forEach { it.close() } // only those still open: another's closed socket may have its number now
        val done = faultEvents().map { it.copy(at = it.at - startedAt) }
        return RunSummary(
            config = config,
            joined = tally.joined,
            failedLogins = tally.failedLogins,
            firstLoginFailure = tally.firstLoginFailure,
            lostConnections = tally.lostConnections,
            delivery = ledger.stats(),
            latency = tally.latency(),
            ranFor = ranFor,
            isFinished = isFinished,
            missingBreakdown = ledger.missingBreakdown(),
            presentAt = tally.joinTimes,
            duplicateSamples = ledger.duplicateSamples(),
            resources = resourceCheckOrNull(),
            bots = names.size,
            visits = tally.visits,
            firstLostConnection = tally.firstLostConnection,
            scenario = scenarioName,
            faults = faultVerdictsOf(done).map { it.judge(tally.visitsOnNodes, ledger::missingSentBetween) },
            faultEvents = done,
        )
    }

    // The quits at the end wait until what was said has arrived, or the drain is over.
    private fun mayQuit(now: Duration): Boolean = now < chatEnd || ledger.isSettled || now >= chatEnd + DRAIN

    private val chatEnd: Duration get() = config.settleBefore + config.duration

    private fun onClientEvent(event: ClientEvent) {
        expectations.onEvent(event)
        val number = numberOf.getValue(event.client)
        touched += number
        tally.record(number, event, clock(), nodeOfClient[number])
    }

    private fun takeOutcomes() {
        for (outcome in connector.takeOutcomes()) {
            when (outcome) {
                is LoginOutcome.Joined -> {
                    val number = numberOf.getValue(outcome.client)
                    val client = LoadClient(number, outcome.connection)
                    nodeOfClient[number] = nodeOf(number, outcome.login)
                    loadClients[number] = client
                    openedClients += client
                    expectations.loggedIn(outcome.client)
                    simulated[number].loggedIn(client, client, clock())
                    receiveFrom(client) // the login may have left output in libssh, and no socket event would tell about it
                }
                is LoginOutcome.Failed -> simulated[numberOf.getValue(outcome.client)].loginFailed(outcome.reason, clock())
            }
        }
    }

    // Writing runs libssh's poll, which may have taken in output without a socket event: read it at once.
    private fun receiveFromTouched() {
        for (number in touched) loadClients[number]?.takeIf { it.isConnected }?.let(::receiveFrom)
        touched.clear()
    }

    private fun receiveFromReadable(handle: (LoadClient) -> Unit = ::receiveFrom) {
        val waiting = loadClients.filterNotNull().filter { it.isConnected }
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

    // What arrives while the bots quit is no longer the chat's: it is left unread.
    private fun discardLines(client: LoadClient) = client.receiveAvailable {}

    private fun receiveFrom(client: LoadClient) {
        client.receiveAvailable { line ->
            expectations.onLine(names[client.number], line)?.let(tally::recordLatency)
        }
    }

    private fun emitRow() {
        val now = clock()
        val servers = serverSampler?.sampleOrNull(now)
        val server = servers?.total
        if (now <= config.settleBefore) serverBefore = server ?: serverBefore
        if (isSettlingAfter) serverAfter = server ?: serverAfter
        onRow(
            StatusRow(
                second = ++second,
                botsPresent = loadClients.count { it?.isPresent == true },
                bots = names.size,
                messages = expectations.messageCount.toLong(),
                messagesPerMinute = tally.sentInLastMinute(),
                latency = tally.lastMinuteLatency(),
                server = server,
                nodes = servers?.nodes.orEmpty(),
                generator = generatorSampler?.sampleOrNull(now),
            ),
        )
        tally.endSecond()
    }

    // After a stop every client that is still connected leaves as a user would, and the server closes each connection.
    private fun quitAll() {
        val connected = loadClients.filterNotNull().filter { it.isConnected }
        connected.forEach { it.quit() }
        val deadline = clock() + QUIT_WAIT
        while (connected.any { it.isConnected } && clock() < deadline) receiveFromReadable(::discardLines)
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

    private fun clock(): Duration = monotonicNow() - startedAt
}
