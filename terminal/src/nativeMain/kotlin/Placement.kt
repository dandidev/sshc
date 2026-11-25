package io.github.dandidev.sshc.terminal

/** Where on the screen [Terminal.show] puts its lines, each variant holding what it needs. */
public sealed interface Placement {
    /** A reply right after the user's Enter, where the cursor is, before the new prompt. */
    public data object Reply : Placement

    /** Something that happened while the user may be typing: above the typed line, or followed by [prompt]. */
    public data class Meanwhile(val prompt: StyledText) : Placement

    /** The last lines of a connection, each on a line of its own; nothing follows them. */
    public data object Last : Placement
}
