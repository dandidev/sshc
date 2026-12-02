package io.github.dandidev.sshc.club.internal

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.text.Text

/** Returns the fingerprint of the key of the user called [name]. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)

/** Returns [name] as a nick, which it must be. */
internal fun nick(name: String) = checkNotNull(Nick.ofOrNull(Text.of(name), reservedFirst = '*')) { name }

/** Returns the presence of the user called [name]. */
internal fun presence(name: String) = Presence(name.hashCode().toLong())

/** What the tests of the club share: a club, the users as a test follows them, and the commands every test applies. */
abstract class ClubTestBase {
    internal val club = Club()
    private val pending = mutableMapOf<Presence, MutableList<ClubEvent>>()
    private val profiles = mutableMapOf<Presence, Profile>()
    private val fingerprints = mutableMapOf<Presence, Fingerprint>()

    // Takes everything the club has, keeps it by presence and follows how each person looks from what they were told.
    private fun drain() {
        for ((presence, events) in club.takeEvents()) {
            pending.getOrPut(presence) { mutableListOf() } += events
            for (event in events) {
                when (event) {
                    is ClubEvent.Welcome -> profiles[presence] = event.profile
                    is ClubEvent.NickChanged -> if (event.fingerprint == fingerprints[presence]) profiles[presence] = event.profile
                    is ClubEvent.ColorChanged -> profiles[presence] = event.profile
                    else -> {}
                }
            }
        }
    }

    /** A person followed by their presence, with what the club has told them. */
    protected inner class Person(val presence: Presence, val fingerprint: Fingerprint) {
        /** How the person looks, from what the club has told them. */
        val profile: Profile
            get() {
                drain()
                return checkNotNull(profiles[presence]) { "${fingerprint.text} was not welcomed" }
            }

        /** Returns what the club had for this person since the last call. */
        fun takeEvents(): List<ClubEvent> {
            drain()
            return pending.remove(presence).orEmpty()
        }
    }

    /** Asks the club to let [wantedNick] in with the key [fingerprint]; what comes of it is the person's events. */
    protected fun tryJoin(
        wantedNick: String,
        presence: Presence = presence(wantedNick),
        fingerprint: Fingerprint = fingerprint(wantedNick),
    ): Person {
        fingerprints[presence] = fingerprint
        club.apply(ClubCommand.Join(presence, fingerprint, nick(wantedNick), NickColor.RED))
        return Person(presence, fingerprint)
    }

    protected fun join(
        wantedNick: String,
        presence: Presence = presence(wantedNick),
        fingerprint: Fingerprint = fingerprint(wantedNick),
    ): Person = tryJoin(wantedNick, presence, fingerprint)

    protected fun joined(wantedNick: String) = join(wantedNick).also { it.takeEvents() }

    protected fun say(user: Person, text: String) = club.apply(ClubCommand.Say(user.presence, text))

    protected fun leave(user: Person) = club.apply(ClubCommand.LeaveClub(user.presence))

    protected fun changeNick(user: Person, wantedNick: String) =
        club.apply(ClubCommand.ChangeNick(user.presence, nick(wantedNick)))

    protected fun changeColor(user: Person, color: NickColor) =
        club.apply(ClubCommand.ChangeColor(user.presence, color))
}
