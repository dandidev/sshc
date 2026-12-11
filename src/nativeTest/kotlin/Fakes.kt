package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.command.nickOrNull
import io.github.dandidev.sshc.house.Badge
import io.github.dandidev.sshc.house.Butler
import io.github.dandidev.sshc.house.Mailroom
import io.github.dandidev.sshc.house.WaitingLines
import io.github.dandidev.sshc.house.outputTo
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.protection.FloodGuard
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.ssh.ClientId
import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.visitlog.VisitLog
import kotlin.time.Duration

/** A real club that notes what it is given, and gives its events one person at a time, as a test follows one visit at a time. */
internal class RecordingClub(private val club: Club = Club()) : Club by club {
    /** The commands given to the club, oldest first. */
    val applied = mutableListOf<ClubCommand>()

    /** The mailroom of this club, which the parts of a house under test send through, so that what they send is noted. */
    val mailroom = Mailroom(this)

    override fun apply(command: ClubCommand) {
        applied += command
        club.apply(command)
    }

    /** Returns what the club has for [presence] since the last call. */
    fun takeEvents(presence: Presence): List<ClubEvent> = mailroom.takeFor(presence)
}

/** A real club whose commands wait until [answer], as one that has to ask the others first. */
internal class DelayedClub(private val club: RecordingClub = RecordingClub()) : Club {
    private val waiting = mutableListOf<ClubCommand>()

    /** The commands given to it, oldest first, answered or not. */
    val given = mutableListOf<ClubCommand>()

    override fun apply(command: ClubCommand) {
        given += command
        waiting += command
    }

    /** Applies everything that waits. */
    fun answer() {
        waiting.forEach(club::apply)
        waiting.clear()
    }

    override fun takeEvents(): Map<Presence, List<ClubEvent>> = (club as Club).takeEvents()

    override fun snapshot(): ByteArray = (club as Club).snapshot()
}

/**
 * Returns the butler of [client] with [badge], put together as the reception does, with a screen on [server], which
 * sends through this club's mailroom.
 */
internal fun RecordingClub.butlerOf(
    server: SshServer,
    client: ClientId,
    log: VisitLog,
    badge: Badge,
    floodGuard: FloodGuard,
): Butler {
    val screen = Screen(output = server.outputTo(client), profile = { badge.profile })
    return Butler(client, log, server, badge, screen, mailroom, floodGuard, { NickColor.RED }, WaitingLines { Duration.ZERO })
}

/** Returns [name] as a nick, which it must be. */
internal fun nick(name: String) = checkNotNull(nickOrNull(Text.of(name))) { name }

/** Returns the fingerprint of the key that [name] logs in with, as [FakeClient] has it. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)

/** Returns the presence of [name] in a club of its own, which the program's tests use where no client is involved. */
internal fun presence(name: String) = Presence(NODE, RUN, name.hashCode().toLong())

/** The node a test's house is, where one is enough. */
internal val NODE = NodeId(1)

/** The run of the program that the tests' houses are in. */
internal const val RUN = 1L

/** A club base that says what it is called to, and does what a test gives it for each [advance]. */
internal class FakeCluster(override val club: Club = Club()) : ClubBase {
    override val node: NodeId = NODE
    override val wakeFds: List<Int> = emptyList()

    /** The stop the cluster asks for, or null. */
    var stopRequest: StopRequest? = null

    override fun stopRequestOrNull(): StopRequest? = stopRequest

    /** What the cluster has been asked, in order: `advance` and `close`. */
    val calls = mutableListOf<String>()

    /** How long the cluster says it is until it has something to do. */
    var dueIn: Duration = Duration.INFINITE

    /** What the cluster does on its [advance], given how many there have been. */
    var onAdvance: (Int) -> Unit = {}

    override fun advance() {
        calls += "advance"
        onAdvance(calls.count { it == "advance" })
    }

    override fun timeUntilDue(): Duration = dueIn

    override fun close() {
        calls += "close"
    }
}

