package io.github.dandidev.sshc.command

import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.screen.Screen
import io.github.dandidev.sshc.text.Text

/**
 * Returns [name] as a nick, or null if it is none: the program's one way to check a name, at the door and at `/nick`
 * alike, with the screen's mark as the character no nick starts with, so that none passes for a server line.
 */
internal fun nickOrNull(name: Text): Nick? = Nick.ofOrNull(name, Screen.NOTICE_MARK)
