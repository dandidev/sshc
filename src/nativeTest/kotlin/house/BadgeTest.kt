package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.RecordingClub
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.presence
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a badge says of its person, and that what is sent with it goes under their presence. */
class BadgeTest {
    private val club = RecordingClub()
    private val badge = club.badgeFor(presence("alice"), fingerprint("alice"), Profile("alice", NickColor.RED))

    @Test
    fun `what is sent with a badge goes under its presence`() {
        badge.send(ClubCommand::LeaveClub)
        assertEquals(ClubCommand.LeaveClub(presence("alice")), club.applied.single())
    }

    @Test
    fun `the badge shows the nick and color the club gave the person last`() {
        badge.note(listOf(ClubEvent.NickChanged("alice", fingerprint("alice"), Profile("carol", NickColor.RED))))
        badge.note(listOf(ClubEvent.ColorChanged(Profile("carol", NickColor.BLUE))))
        assertEquals(Profile("carol", NickColor.BLUE), badge.profile)
    }

    @Test
    fun `someone else's new nick is not written on the badge`() {
        badge.note(listOf(ClubEvent.NickChanged("bob", fingerprint("bob"), Profile("dave", NickColor.GREEN))))
        assertEquals(Profile("alice", NickColor.RED), badge.profile)
    }

    @Test
    fun `the answers taken with the badge are noted on it`() {
        club.apply(ClubCommand.Join(presence("alice"), fingerprint("alice"), nick("alice"), NickColor.RED))
        badge.takeAnswers()
        badge.send { ClubCommand.ChangeNick(it, nick("carol")) }
        badge.takeAnswers()
        assertEquals("carol", badge.profile.nick)
    }
}
