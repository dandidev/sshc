package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.presence
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a badge says of its person. */
class BadgeTest {
    private val badge = Badge(presence("alice"), fingerprint("alice"), Profile("alice", NickColor.RED))

    @Test
    fun `the badge shows the nick and color the club gave the person last`() {
        badge.note(listOf(ClubEvent.Renamed("alice", fingerprint("alice"), Profile("carol", NickColor.RED))))
        badge.note(listOf(ClubEvent.ColorChanged(Profile("carol", NickColor.BLUE))))
        assertEquals(Profile("carol", NickColor.BLUE), badge.profile)
    }

    @Test
    fun `someone else's new nick is not written on the badge`() {
        badge.note(listOf(ClubEvent.NickChanged("bob", fingerprint("bob"), Profile("dave", NickColor.GREEN))))
        assertEquals(Profile("alice", NickColor.RED), badge.profile)
    }
}
