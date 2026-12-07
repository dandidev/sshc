package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.raft.internal.DiskStorage
import io.github.dandidev.sshc.raft.internal.LibRaftNode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// The API of the module `raft`: the only file that declares anything public. A [RaftNode] is given [RaftEvent]s and
// answers each with a [RaftUpdate]: what the caller is to write, send and apply. Nothing here is libraft's, and the
// module writes no disk and uses no network.

/** The name of a node in the cluster, a number above 0, the same on every node. */
public value class NodeId(public val number: Long)

/** What a [LogEntry] is for. */
public enum class EntryKind {
    /** A command of the caller, which is applied once it is on a majority. */
    COMMAND,

    /** The cluster's members, which the module itself writes and reads. */
    CONFIGURATION,

    /** An entry without content, which the module writes where it needs one. */
    BARRIER,
}

/** One entry of the log, its [term] being the term of the leader that made it. */
public class LogEntry(public val term: Long, public val kind: EntryKind, public val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is LogEntry && other.term == term && other.kind == kind && other.bytes.contentEquals(bytes)

    override fun hashCode(): Int = 31 * (31 * term.hashCode() + kind.hashCode()) + bytes.contentHashCode()

    override fun toString(): String = "LogEntry($term, $kind, ${bytes.size} bytes)"
}

/**
 * The state of the caller as of the entry [index] of the log, whose term is [term], with the cluster's members as of
 * then, [configuration], which the entry [configurationIndex] made: what the log before it can be dropped for.
 */
public class Snapshot(
    public val index: Long,
    public val term: Long,
    public val configurationIndex: Long,
    public val configuration: ByteArray,
    /** The caller's state, as the caller wrote it. */
    public val state: ByteArray,
)

/** A [snapshot] to write, and the index the log is to start at after it, [logFrom]: what is before is dropped. */
public class SnapshotToWrite(public val snapshot: Snapshot, public val logFrom: Long)

/**
 * What a node has on its disk: the [term] it knows, whom it [votedFor] in it, if anyone, its last [snapshot], if any,
 * and its log from index [firstIndex], which is 1 without a snapshot.
 */
public class SavedState(
    public val term: Long,
    public val votedFor: NodeId?,
    public val entries: List<LogEntry>,
    public val firstIndex: Long = 1,
    public val snapshot: Snapshot? = null,
)

/** Something that happened, at [now], a time on the clock the caller keeps, from any start. */
public sealed interface RaftEvent {
    /** The time of the event, which never goes back. */
    public val now: Duration

    /** The node starts: [saved] is what it had on disk, or null on an empty disk, where the node begins a new cluster. */
    public class Start(override val now: Duration, public val saved: SavedState?) : RaftEvent

    /** A message from the node [from] arrived, as the [bytes] that its module made of it; a damaged one is dropped. */
    public class Received(override val now: Duration, public val from: NodeId, public val bytes: ByteArray) : RaftEvent

    /** The time the module asked for, in [RaftUpdate.nextTimeoutAt], has come. */
    public class TimePassed(override val now: Duration) : RaftEvent

    /** The caller has a [command] for the cluster; only the leader takes it, see [RaftUpdate.wasSubmitRefused]. */
    public class Submit(override val now: Duration, public val command: ByteArray) : RaftEvent

    /** The log entries up to index [lastIndex] are on the disk now. */
    public class Persisted(override val now: Duration, public val lastIndex: Long) : RaftEvent

    /**
     * The caller's [state] as of the last command it was given to apply, which it was asked for with
     * [RaftUpdate.isSnapshotDue]; the node makes a snapshot of it, see [RaftUpdate.snapshotToPersist].
     */
    public class SnapshotTaken(override val now: Duration, public val state: ByteArray) : RaftEvent

    /** The snapshot of [RaftUpdate.snapshotToInstall] is on the disk now. */
    public class SnapshotPersisted(override val now: Duration) : RaftEvent
}

/** The term and the vote that must be on the disk before any message is sent. */
public class TermAndVote(public val term: Long, public val votedFor: NodeId?)

/** Entries to write from index [firstIndex] on, so that whatever the log has from there is replaced. */
public class EntriesToPersist(public val firstIndex: Long, public val entries: List<LogEntry>)

/** A message for the node [to], as [bytes]; the node's module reads them. */
public class Outgoing(public val to: NodeId, public val bytes: ByteArray)

/**
 * What the caller is to do after an event, in this order: write [termAndVote] and [entries], and only then send
 * [messages]; apply [committed]; and call again with [RaftEvent.TimePassed] at [nextTimeoutAt]. Each of the first
 * two is null if there is nothing to write. [nextTimeoutAt] is null if the time asked for last is still the one. A
 * snapshot, if there is one, is written before anything else.
 */
public class RaftUpdate(
    public val termAndVote: TermAndVote?,
    public val entries: EntriesToPersist?,
    public val messages: List<Outgoing>,
    public val committed: List<ByteArray>,
    public val nextTimeoutAt: Duration?,
    /** Whether a [RaftEvent.Submit] was turned down, as the node is not the leader. */
    public val wasSubmitRefused: Boolean,
    /** Whether the caller is to give its state with [RaftEvent.SnapshotTaken], once it has applied [committed]. */
    public val isSnapshotDue: Boolean = false,
    /** The snapshot the node made of the caller's state, to write, or null. */
    public val snapshotToPersist: SnapshotToWrite? = null,
    /**
     * The snapshot the leader sent, as this node is too far behind, or null: the caller writes it, takes its state as
     * its own instead of what it had, and tells [RaftEvent.SnapshotPersisted].
     */
    public val snapshotToInstall: SnapshotToWrite? = null,
)

/**
 * One node of a cluster, and the one way into the module. Reactor thread only. An interface, so that a test can put a
 * node of its own in its place.
 */
public interface RaftNode {
    /** Whether the node is the leader now. */
    public val isLeader: Boolean

    /** The leader as the node knows it now, or null if it knows none. */
    public val leader: NodeId?

    /** Takes [event] and returns what is to be done about it. Nothing may be called after [close]. */
    public fun step(event: RaftEvent): RaftUpdate

    /** Frees what the node holds. */
    public fun close()

    public companion object {
        /**
         * How often a leader tells its followers that it is there, and so what is committed, unless told otherwise: a
         * follower applies a command only then, so this is what a person on a follower waits for most (libraft's own
         * is 100 ms; measured in `docs/load-run.md`).
         */
        public val DEFAULT_HEARTBEAT: Duration = 50.milliseconds

        /** How many entries are applied between two snapshots, unless told otherwise. */
        public const val DEFAULT_SNAPSHOT_EVERY: Long = 5_000

        /**
         * How many entries before a snapshot the log keeps, unless told otherwise, so that a node that is that far
         * behind still gets entries and not the whole snapshot.
         */
        public const val DEFAULT_SNAPSHOT_KEEP: Long = 1_000

        /**
         * Returns the node [id] of a cluster of the voters [voters], which holds [id] too, which as the leader is due
         * every [heartbeat], and asks for a snapshot every [snapshotEvery] entries applied, keeping [snapshotKeep]
         * before it. [seed] makes the choice of its election times, which differ among the nodes so that they don't
         * ask for votes at once.
         */
        public fun create(
            id: NodeId,
            voters: List<NodeId>,
            seed: Int,
            heartbeat: Duration = DEFAULT_HEARTBEAT,
            snapshotEvery: Long = DEFAULT_SNAPSHOT_EVERY,
            snapshotKeep: Long = DEFAULT_SNAPSHOT_KEEP,
        ): RaftNode = LibRaftNode(id, voters, seed, heartbeat, snapshotEvery, snapshotKeep)
    }
}

/** Raised where the disk fails or holds what can't be right; the program must not go on after it. */
public class StorageException(message: String) : Exception(message)

/**
 * What a node keeps on its disk, in a directory of its own: [load] once at the start, then [write] whatever a
 * [RaftUpdate] says to write, before anything is sent. Reactor thread only.
 */
public interface RaftStorage {
    /**
     * Returns what is on the disk, or null on an empty one, where the node begins a new cluster; a log cut short at its
     * end is cut off, and anything else that is wrong is a [StorageException].
     */
    public fun load(): SavedState?

    /** Writes [termAndVote] and [entries], if any, and returns once they are on the disk. */
    public fun write(termAndVote: TermAndVote?, entries: EntriesToPersist?)

    /**
     * Writes the snapshot of [toWrite] in place of the one before, then drops the log before [SnapshotToWrite.logFrom],
     * and returns once both are on the disk; a log that ends before it is left empty, to go on from there.
     */
    public fun writeSnapshot(toWrite: SnapshotToWrite)

    /** Frees what the storage holds. */
    public fun close()

    public companion object {
        /**
         * Returns the storage in the directory [directory], which is made if it isn't there; a write that takes
         * [slowAfter] or more is told to [onSlowWrite] with its time, and goes on.
         */
        public fun open(directory: String, slowAfter: Duration = 1.seconds, onSlowWrite: (Duration) -> Unit): RaftStorage =
            DiskStorage(directory, slowAfter, onSlowWrite)
    }
}
