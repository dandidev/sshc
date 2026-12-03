package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.text.Text

/** Returns [name] as a nick, which it must be. */
internal fun nick(name: String): Nick = checkNotNull(Nick.ofOrNull(Text.of(name), Screen.NOTICE_MARK)) { name }
