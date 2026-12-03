package io.github.dandidev.sshc

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Fingerprint
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.command.nickOrNull
import io.github.dandidev.sshc.text.Text
import io.github.dandidev.sshc.house.Badge
import io.github.dandidev.sshc.house.Visit

/** A real club that notes what it is given, and gives its events one person at a time, as a test follows one visit at a time. */
internal class RecordingClub(private val club: Club = Club()) : Club by club {
    /** The commands given to the club, oldest first. */
    val applied = mutableListOf<ClubCommand>()

    private val unshown = mutableMapOf<Presence, MutableList<ClubEvent>>()

    override fun apply(command: ClubCommand) {
        applied += command
        club.apply(command)
    }

    /** Returns what the club has for [presence] since the last call. */
    fun takeEvents(presence: Presence): List<ClubEvent> {
        for ((someone, events) in takeEvents()) unshown.getOrPut(someone) { mutableListOf() } += events
        return unshown.remove(presence).orEmpty()
    }

    /** Returns the badge of [presence] for the key [fingerprint] and [profile], as the reception gives one, so that what is sent with it is noted. */
    fun badgeFor(presence: Presence, fingerprint: Fingerprint, profile: Profile) =
        Badge(presence, fingerprint, profile, ::apply) { takeEvents(presence) }
}

/** Shows the visit what [club] has for its person, as the event loop does, which shows only when there is something. */
internal fun Visit.showEvents(club: RecordingClub) {
    val events = club.takeEvents(presence)
    if (events.isNotEmpty()) show(events)
}

/** Returns [name] as a nick, which it must be. */
internal fun nick(name: String) = checkNotNull(nickOrNull(Text.of(name))) { name }

/** Returns the fingerprint of the key that [name] logs in with, as [FakeClient] has it. */
internal fun fingerprint(name: String) = Fingerprint("SHA256:$name", short = name)

/** Returns the presence of [name] in a club of its own, which the program's tests use where no client is involved. */
internal fun presence(name: String) = Presence(name.hashCode().toLong())
