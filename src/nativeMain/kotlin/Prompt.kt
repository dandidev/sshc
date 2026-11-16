package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.CurrentRoom
import io.github.dandidev.sshc.chat.Profile

/** What stands before the text a person types: their nick in their color, and the private room they are in. */
internal data class Prompt(val user: Profile, val room: CurrentRoom)
