package io.github.dandidev.sshc.load.fault

/** What the fault program has written to [FAULT_EVENTS_FILE] in the folder [directory], read as it comes. One thread only. */
internal class FaultFollower(directory: String) {
    private val tail = FileTail("$directory/$FAULT_EVENTS_FILE")

    /** Returns the events written since the last call. */
    fun takeNew(): List<FaultEvent> = tail.takeNewLines().mapNotNull(::faultEventOrNull)
}
