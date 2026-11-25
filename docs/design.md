# Design: the parts

The parts the [user stories](stories.md) need, and who owns what, agreed before naming any class. The numbers in brackets are stories. The classes follow in section 10. It replaces the earlier target, `classes.md` and `how-it-will-work.md`, now deleted.

## 1. What is stored where
- **User:** nick, color and the events not shown yet (4, 30).
- **Room:** its users, a bounded list of its last messages, and its rule for who gets an event (2, 21). It doesn't know where its users are.
- **Chat:** every user and the room, and the name rules (3, 14).
- **Connection:** the screen's state (width, rlwrap mode) and the bytes in and out (25, 27, 33).

## 2. Who decides what
- **Chat:** whether a name is free, a color exists (3, 5, 14).
- **Room:** who gets an event: only its users, never anyone else (2).
- **Program:** when a visit ends and why, the message limit and the drops (31–33).
- **Terminal:** what a line is and how the screen looks (8, 25–27).
- **Membership:** everyone who joins is in `#main` until they leave the chat. Private rooms (stories 9–21) were built and then taken out again in 2026-11, to start again from a simpler base; see `docs/rooms.md` for what they were.

## 3. Output
Two kinds: a **reply** to the user's own line goes where the cursor is, before the new prompt (3, 5, 22–27); an **event** from elsewhere goes above the typed line (1, 2, 4, 9, 15, 17, 28–31). Three steps, each knowing one thing:
1. whoever causes it gives data, such as "Joined" with the user's profile;
2. the program turns it into words and colors;
3. only the terminal formats it and writes it, in one place.

The prompt is a part of its own: nick and color.

## 4. Input and commands
1. The terminal makes whole lines out of bytes (7, 8).
2. A line becomes a command.
3. The command calls whoever owns the knowledge: the terminal (`/width`, `/rlwrap`), the chat (say, nick, color, msg, go, leave, delete, rooms), or the program (`/quit`, `/help`, the message limit).

All commands are in one list, in the program; each command is one object with its name, usage, help and what it calls. The chat and the terminal don't know `/` commands, only the operations they offer. `/help` prints the list.

## 5. User and visit
- **User:** lives in the chat until they quit.
- **Visit:** lasts one connection, joins the user to the connection and its terminal, and decides when and why it ends. A new login ends the old visit and starts a new one for the same user (30). Command handling and writing move out of it.

## 6. The loop
One thread that only decides when: wait, serve input, serve events. It wakes on a signal from a client (input, an end, room in its window, a lost connection, a quit that ran out of time) or at the next time in the `WakeSchedule`, which holds the times nothing signals (a login's limit, a quit's grace) and wakes it a slack after the earliest, so that times close together are one wake; with nothing scheduled it waits without a limit, and there is no periodic check. See `architecture.md`, "Loop round".

## 7. Limits
- Message limit and flooding: the program (31).
- Each room's history: the room (21).
- Input and output size: the `ssh` module (32, 33).

## 8. Log
One `Log` writes every line, on its own thread, from a closed list of entries (`LogEntry`): `CONNECT` for the chat's answer to a person who asked to come in, `LEAVE` when someone who was in leaves, `DROP` for a login that was thrown out, and notes, all in the same columns. The lines are in [how-it-works.md](how-it-works.md#the-log).

## 9. Three nodes
The server will run on three nodes kept in step by Raft. The design leaves room for it now; Raft itself comes later.
- **Replicated, the same on every node:** users (nick, color), the room (users, history), and who is logged in on which node (14).
- **Local, on the user's node:** the connection, the terminal, the visit, the events not written yet, and the message limit.
- **The chat is a deterministic state machine:** every change is a command, applied in the same order on every node, giving the same events. Randomness and time come in the command, decided by the node that proposes it (`Join(alice, color = red)`); the chat adds none.
- **One narrow border:** a node proposes a command (`propose(Say(alice, "szia"))`), and the log hands commands back in order (`apply`). Now a local log applies at once; later Raft does it after a majority, and the chat doesn't notice.
- **Replies are events:** a replicated command's reply arrives after the majority, so it goes above the typed line; the prompt never waits. Only local commands (`/help`, `/width`, `/rlwrap`, usage, unknown command) reply at the cursor.
- **A new login on another node** (30) is a replicated `Join`; the chat refuses it while the key is in the chat ("you are already logged in"), so there is no takeover.
- **Drops** are replicated events, so every node knows; the message limit itself stays local.
- **A node is lost:** the leader appends a `LeaveChat` for each user on it, so the others see "alice left" (29).
- **A node is cut off:** until the leader declares it lost, its users get "not sent: the server is unavailable"; once it counts as lost, it drops its users ("server unavailable, please reconnect"), so they log in to a working node and the two views never clash.

## 10. Classes
**Output**
- `ChatEvent` (sealed, `chat`): what happened in the chat, replies to replicated commands included ("name is taken").
- `Notice` (sealed, program): the local messages: help, usage, unknown command, message limit, drops, shutdown, "not sent".
- `ChatView` (object, program): turns a `ChatEvent` or a `Notice` into a colored line.
- `Prompt` (data class, program): nick and color.
- `Placement` (sealed, `terminal`): `Reply` at the cursor, only for local notices; `Event(prompt)` above the typed line, for every `ChatEvent`, with the prompt that rlwrap mode and the first output need; `Last` for the closing notices, on a line of their own with nothing after them.
- `Terminal.show(lines, placement)`: the one place that shows text.

**Input and commands**
- `UserCommand` (enum, program): what a user types; one entry per command, with its word, arguments, help, whether it needs an argument, and its own `run`. An enum, as Kotlin/Native can't list a sealed type's variants and `/help` needs the complete list. Local.
- `ChatCommand` (sealed data classes, `chat`): one change of the chat's state (`Join`, `Say`, `ChangeNick`, `ChangeColor`, `LeaveChat`); what goes to the log. Replicated.
- `CommandLog` (interface, program): `propose` and `apply`; a local version now, Raft later.

**The chat's state (replicated)**
- `Chat` (class, `chat`): the state machine; `apply(ChatCommand)` updates the state and returns events with their recipients.
- `Admission` (sealed, `chat`): what the chat made of a person who asked to come in: `Admitted(nick)`, `NickNotAllowed`, `AlreadyIn` or `NickTaken(nick)`. `Chat.apply` gives it for a `Join`; the program only carries it out.
- `User` (class, `chat`): nick, color, and the node they are on.
- `Room` (class, `chat`): users, bounded history, and who gets an event. One room, `#main`; with more rooms, what differs between them is decided in `Chat`, so a later split finds every place.

**The local side**
- `Visit` (class, program, was `ClientSession`): one visit; joins the user to the connection and its `Terminal`, and decides when and why it ends. Command handling and writing move out.
- `VisitRegistry` (class, program, was `Sessions`): the node's visits by user; begins them by carrying out the chat's `Admission`, and ends them: the one home of what follows an end (the leave, the log line, the close). It hands the events of `apply` to the visit on this node.
- `LeaveReason` (sealed, program): why a visit ends: `Quit`, `Dropped(reason)` or `Lost(error)`. `Visit.leaveReason` gives it, from the moment the end is decided.
- `FloodGuard` and `EventLoop`: unchanged.
- `ssh`: unchanged; with `ClientSession` gone, "session" means only the SSH session.

## 11. Order of work
Each step is one pull request that passes `fullCheck`:
1. **Output** (done): `Notice`, `Placement`, `Prompt`, `Terminal.write`; the user sees the same as before.
2. **Commands** (done): `UserCommand`, one object per command; `/help` comes from the list.
3. **Renames** (done): `ClientSession` → `Visit`, `Sessions` → `VisitRegistry`.
4. **The chat as a state machine** (done): `ChatCommand`, a local `CommandLog`, the color in the command, replies as events.
5. **Rooms** (done, then taken out): `RoomId`, private rooms, `/msg` and `@`, `/go`, `/leave`, `/delete`, `/rooms` and the limit on private rooms were built in several pull requests, and taken out again in 2026-11.
6. **Simplify** (2026-11, one branch): the private rooms, the grace period for a lost connection, the polling timing with its mode switch and interface, and the free `/help` (every typed line now counts) went; what is left is one room.

## Open for later
- **The deeper `ssh`:** a narrower contract for the loop.
- **Archive:** `#main` messages saved daily, compressed, and searchable.
- **Logging:** rethink once the threads are reconsidered.
- **Raft itself:** a library or our own, the link between nodes, snapshots and log compaction.
- **With Raft, a join is applied later:** `VisitRegistry.openOrNull` takes the `Admission` from the answer of `propose` and reads the user right after, which only the local log allows; the visit must then wait for the applied join and its answer.
- **Command ids:** so that a command sent again after a leader change is applied once.
- **Users on other nodes:** their events must not pile up in this node's users, which no visit takes from.
