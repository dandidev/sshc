package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

// The shape of the crowd as shares of the run, so that a short run has the shape of a long one: of 3 hours, the room
// fills for 10 minutes, empties for 15, a surge takes 3 minutes to rise and 10 to fade.
private const val RAMP_UP_SHARE = 1.0 / 18
private const val RAMP_DOWN_SHARE = 1.0 / 12
private const val SURGE_RISE_SHARE = 1.0 / 60
private const val SURGE_FADE_SHARE = 1.0 / 18
private const val SURGES = 3
private const val SLOW_WAVES = 3.3 // waves of the slow drift in the run: about 55 minutes each in 3 hours
private const val FAST_WAVES = 7.8 // and of the faster one, about 23 minutes

// What is present, as shares of the most that may be: the drift between 0.27 and 0.73 of it (40 and 110 of 150) and a
// surge adding 0.27 (40 of 150), which never takes the room above the limit.
private const val DRIFT_LOW = 0.27
private const val DRIFT_HIGH = 0.73
private const val SURGE_SIZE = 0.27
private const val SLOW_DRIFT_SHARE = 0.6
private const val SURGES_FIRST_AT = 0.15 // surges come between this share of the run and
private const val SURGES_LAST_AT = 0.85 // this one, one in each third of that stretch

// A visit is the shortest plus the rest of the longest times this share cubed, so that most are short.
private const val VISIT_SKEW = 3
private const val VISIT_MEAN_SHARE = 1.0 / (VISIT_SKEW + 1) // of the rest, on average

// How often a bot comes: a regular user a lot, a user now and then, an occasional one rarely, as shares of the users.
private const val REGULAR_USER_SHARE = 0.2
private const val USUAL_USER_SHARE = 0.5
private const val REGULAR_WEIGHT = 5
private const val USUAL_WEIGHT = 2
private const val OCCASIONAL_WEIGHT = 1
private const val NEWCOMER_BOOST = 3 // a bot that has not come yet is this much likelier to, so that every bot comes

private const val PLACE_TRIES = 200

/**
 * Returns the visits of each bot of a run of a crowd, in the order of the bot numbers: the room fills and empties
 * along a curve of how many are present (a slow drift, a few quick surges, a fill at the start and an emptying at the
 * end), and the visits are made to fit it, so that each user has a life of its own, with visits of random length and
 * as often as that user usually comes, and never more than the config allows are present. No visit waits for another
 * to end. The longest visit is the [config]'s stay and the shortest time a bot is away is its away (and, after a crash or
 * a reset, the server's grace besides); every random choice comes from [random]. Every bot comes at least once, and the
 * last leave of each is a quit.
 */
internal fun crowdVisits(config: LoadConfig, random: Random): List<List<Visit>> {
    val limit = minOf(config.maxPresent, config.users)
    val seconds = config.duration.inWholeSeconds.toInt()
    val shortest = maxOf((config.stay / 10).inWholeSeconds, SHORTEST_VISIT.inWholeSeconds).toInt()
    val longest = maxOf(config.stay.inWholeSeconds.toInt(), shortest)
    val meanVisit = shortest + (longest - shortest) * VISIT_MEAN_SHARE
    val emptyFrom = seconds - (seconds * RAMP_DOWN_SHARE).toInt()
    val curve = PresenceCurve(seconds, limit, random)
    val weights = userWeights(config.users, random)
    val plan = List(config.users) { mutableListOf<Visit>() }
    val presentUntil = IntArray(config.users) { -1 }
    val mayComeAt = IntArray(config.users)
    val presence = IntArray(seconds + 1) // planned, to put in the bots no arrival has chosen

    fun place(bot: Int, start: Int, end: Int, leave: Leave) {
        plan[bot] += Visit(config.settleBefore + start.seconds, config.settleBefore + end.seconds, leave)
        presentUntil[bot] = end
        mayComeAt[bot] = end + config.away.inWholeSeconds.toInt() + if (leave == Leave.QUIT) 0 else config.serverLostGrace.inWholeSeconds.toInt()
        for (second in start..<end) presence[second]++
    }

    for (second in 0..<seconds - shortest) {
        val expected = curve.at(second) / meanVisit
        val arrivals = floor(expected).toInt() + if (random.nextDouble() < expected - floor(expected)) 1 else 0
        repeat(arrivals) {
            if (presentUntil.count { it > second } >= limit) return@repeat
            val bot = chooseBot(second, presentUntil, mayComeAt, weights, plan, random) ?: return@repeat
            val length = shortest + ((longest - shortest) * powerOf(random.nextDouble(), VISIT_SKEW)).toInt()
            // A visit that would go on into the emptying ends somewhere in it, no later than it would have, so that the room is empty at the end.
            val naturalEnd = min(second + length, seconds)
            val end = if (naturalEnd <= emptyFrom) naturalEnd else maxOf(emptyFrom, second + shortest).let { it + random.nextInt(naturalEnd - it + 1) }
            val leave = if (end >= seconds) Leave.QUIT else leaveOf(config.abrupt, random)
            place(bot, second, end, leave)
        }
    }

    for (bot in plan.indices.filter { plan[it].isEmpty() }) {
        val start = (0..<PLACE_TRIES).map { random.nextInt(seconds - shortest) }.plus(0..<seconds - shortest)
            .firstOrNull { candidate -> (candidate..<candidate + shortest).all { presence[it] < limit } }
        val chosen = checkNotNull(start) { "no room for bot $bot at any time: the limit $limit is too small for the run" }
        place(bot, chosen, chosen + shortest, Leave.QUIT)
    }

    return plan.map { visits ->
        val sorted = visits.sortedBy { it.start }
        sorted.dropLast(1) + sorted.last().copy(leave = Leave.QUIT)
    }
}

private fun powerOf(value: Double, exponent: Int): Double {
    var result = 1.0
    repeat(exponent) { result *= value }
    return result
}

private fun leaveOf(abrupt: Double, random: Random): Leave =
    if (random.nextDouble() < abrupt) listOf(Leave.VANISH, Leave.RESET).random(random) else Leave.QUIT

// The bot that comes at [second], by how often each usually comes, among those that are not here and may come back; null if none may.
private fun chooseBot(
    second: Int,
    presentUntil: IntArray,
    mayComeAt: IntArray,
    weights: IntArray,
    plan: List<List<Visit>>,
    random: Random,
): Int? {
    val candidates = plan.indices.filter { presentUntil[it] <= second && mayComeAt[it] <= second }
    if (candidates.isEmpty()) return null
    fun weightOf(bot: Int) = weights[bot] * if (plan[bot].isEmpty()) NEWCOMER_BOOST else 1
    var pick = random.nextInt(candidates.sumOf(::weightOf))
    for (bot in candidates) {
        pick -= weightOf(bot)
        if (pick < 0) return bot
    }
    return candidates.last()
}

private fun userWeights(users: Int, random: Random): IntArray {
    val order = (0..<users).shuffled(random)
    val regular = (users * REGULAR_USER_SHARE).toInt()
    val usual = (users * USUAL_USER_SHARE).toInt()
    val weights = IntArray(users) { OCCASIONAL_WEIGHT }
    order.take(regular).forEach { weights[it] = REGULAR_WEIGHT }
    order.drop(regular).take(usual).forEach { weights[it] = USUAL_WEIGHT }
    return weights
}

/** How many should be present at each second of a run of [seconds], at most [limit]: a drift, surges, a fill and an emptying. */
private class PresenceCurve(private val seconds: Int, private val limit: Int, random: Random) {
    private val slowPhase = random.nextDouble() * 2 * PI
    private val fastPhase = random.nextDouble() * 2 * PI
    private val surgeStarts = List(SURGES) { index ->
        seconds * (SURGES_FIRST_AT + (SURGES_LAST_AT - SURGES_FIRST_AT) * (index + random.nextDouble()) / SURGES)
    }

    fun at(second: Int): Double {
        val middle = (DRIFT_LOW + DRIFT_HIGH) / 2
        val half = (DRIFT_HIGH - DRIFT_LOW) / 2
        val drift = middle +
            half * SLOW_DRIFT_SHARE * sin(2 * PI * SLOW_WAVES * second / seconds + slowPhase) +
            half * (1 - SLOW_DRIFT_SHARE) * sin(2 * PI * FAST_WAVES * second / seconds + fastPhase)
        val surge = surgeStarts.sumOf { SURGE_SIZE * surgeShape(second - it) }
        val fill = min(1.0, second / (seconds * RAMP_UP_SHARE))
        val empty = min(1.0, (seconds - second) / (seconds * RAMP_DOWN_SHARE))
        return min(drift + surge, 1.0) * limit * fill * empty
    }

    // 0 before the surge, up to 1 as it rises, back to 0 as it fades.
    private fun surgeShape(sinceStart: Double): Double {
        val rise = seconds * SURGE_RISE_SHARE
        val fade = seconds * SURGE_FADE_SHARE
        return when {
            sinceStart < 0 -> 0.0
            sinceStart < rise -> sinceStart / rise
            sinceStart < rise + fade -> 1 - (sinceStart - rise) / fade
            else -> 0.0
        }
    }
}
