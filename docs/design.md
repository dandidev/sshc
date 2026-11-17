# Design: the parts

The parts the [user stories](stories.md) need, and who owns what, agreed before naming any class. The numbers in brackets are stories. The classes follow in section 10. It replaces the earlier target, `classes.md` and `how-it-will-work.md`, now deleted.

## 1. What is stored where
- **User:** nick, color, current room, rooms, and the events not shown yet (4, 11, 30). The current room is the user's own data, so it survives a new login.
- **Room:** its members, a bounded list of its last messages, and its rule for who gets an event (2, 21). It doesn't know where its members are.
- **Chat:** every user and every room, the name rules and the limits (3, 14, 20).
- **Connection:** the screen's state (width, rlwrap mode) and the bytes in and out (25, 27, 33).

## 2. Who decides what
- **Chat:** whether a name is free, a color exists, the recipient is logged in, a conversation exists, the conversation limit holds (3, 5, 14, 18, 20).
- **Room:** who gets an event: only its members, never anyone else (2).
- **Program:** when a visit ends and why, the message limit and the drops (31–33).
- **Terminal:** what a line is and how the screen looks (8, 25–27).
- **Membership:** `/go` to a private room leaves `#main` ("alice left"), `/go #main` joins it again ("alice joined"); private rooms keep their members until `/leave`, `/delete`, or until one of the two leaves the chat, which closes the room. So a user gets nothing from `#main` while in a private room (13), and a notice for every private message wherever they are (10). What isn't for a user never reaches their object, and never their client.

## 3. Output
Two kinds: a **reply** to the user's own line goes where the cursor is, before the new prompt (3, 5, 22–27); an **event** from elsewhere goes above the typed line (1, 2, 4, 9, 15, 17, 28–31). Three steps, each knowing one thing:
1. whoever causes it gives data, such as "Joined" with the user's profile;
2. the program turns it into words and colors;
3. only the terminal formats it and writes it, in one place.

The prompt is a part of its own: nick, color and current room.

## 4. Input and commands
1. The terminal makes whole lines out of bytes (7, 8).
2. A line becomes a command.
3. The command calls whoever owns the knowledge: the terminal (`/width`, `/rlwrap`), the chat (say, nick, color, msg, go, leave, delete, rooms), or the program (`/quit`, `/help`, the message limit).

All commands are in one list, in the program; each command is one object with its name, usage, help and what it calls. The chat and the terminal don't know `/` commands, only the operations they offer. `/help` prints the list.

## 5. User and visit
- **User:** lives in the chat until they quit.
- **Visit:** lasts one connection, joins the user to the connection and its terminal, and decides when and why it ends. A new login ends the old visit and starts a new one for the same user (30). Command handling and writing move out of it.

## 6. The loop
One thread that only decides when: wait, serve input, propose the leaves that fall due, serve events. It wakes on a signal from a client (input, an end, room in its window, a lost connection, a quit that ran out of time) or at the next time in the `WakeSchedule`, which holds the times nothing signals (a login's limit, a quit's grace, a lost connection's grace) and wakes it a slack after the earliest, so that times close together are one wake; with nothing scheduled it waits without a limit, and there is no periodic check. See `architecture.md`, "Loop round".

## 7. Limits
- Message limit and flooding: the program (31).
- Each room's history: the room (21).
- Conversations per user: the chat (20).
- Input and output size: the `ssh` module (32, 33).

## 8. Log
Unchanged for now: the program writes `Connect`, `Drop` and errors, on its own thread.

## 9. Three nodes
The server will run on three nodes kept in step by Raft. The design leaves room for it now; Raft itself comes later.
- **Replicated, the same on every node:** users (nick, color, current room, rooms), rooms (members, history), and who is logged in on which node (14).
- **Local, on the user's node:** the connection, the terminal, the visit, the events not written yet, and the message limit.
- **The chat is a deterministic state machine:** every change is a command, applied in the same order on every node, giving the same events. Randomness and time come in the command, decided by the node that proposes it (`Join(alice, color = red)`); the chat adds none.
- **One narrow border:** a node proposes a command (`propose(Say(alice, "szia"))`), and the log hands commands back in order (`apply`). Now a local log applies at once; later Raft does it after a majority, and the chat doesn't notice.
- **Replies are events:** a replicated command's reply arrives after the majority, so it goes above the typed line; the prompt never waits. Only local commands (`/help`, `/width`, `/rlwrap`, usage, unknown command) reply at the cursor.
- **A new login on another node** (30) is a replicated `Join`; the node with the old visit closes it ("logged in from elsewhere").
- **Drops** are replicated events, so every node knows; the message limit itself stays local.
- **A node is lost:** the leader appends a `LeaveChat` for each user on it, so the others see "alice left" (29).
- **A node is cut off:** until the leader declares it lost, its users get "not sent: the server is unavailable"; once it counts as lost, it drops its users ("server unavailable, please reconnect"), so they log in to a working node and the two views never clash.

## 10. Classes
**Output**
- `ChatEvent` (sealed, `chat`): what happened in the chat, replies to replicated commands included ("name is taken").
- `Notice` (sealed, program): the local messages: help, usage, unknown command, message limit, drops, shutdown, "not sent".
- `ChatView` (object, program): turns a `ChatEvent` or a `Notice` into a colored line.
- `Prompt` (data class, program): nick, color and current room; the room shows only in a private room, as `@bob alice: `.
- `Placement` (sealed, `terminal`): `Reply` at the cursor, only for local notices; `Event(prompt)` above the typed line, for every `ChatEvent`, with the prompt that rlwrap mode and the first output need; `Last` for the closing notices, on a line of their own with nothing after them.
- `Terminal.write(lines, placement)`: the one place that writes.

**Input and commands**
- `UserCommand` (enum, program): what a user types; one entry per command, with its word, arguments, help, whether it needs an argument and counts as a message, and its own `run`. An enum, as Kotlin/Native can't list a sealed type's variants and `/help` needs the complete list. Local.
- `ChatCommand` (sealed data classes, `chat`): one change of the chat's state (`Join`, `Say`, `SayTo`, `GoToMain`, `GoToPrivate`, `LeaveRoom`, `DeleteRoom`, `ListRooms`, `ChangeNick`, `ChangeColor`, `LeaveChat`); what goes to the log. Replicated.
- `CommandLog` (interface, program): `propose` and `apply`; a local version now, Raft later.

**The chat's state (replicated)**
- `Chat` (class, `chat`): the state machine; `apply(ChatCommand)` updates the state and returns events with their recipients.
- `User` (class, `chat`): nick, color, current room, rooms, and the node they are on.
- `Room` (class, `chat`): members, bounded history, and who gets an event. One class for `#main` and private rooms; what differs is decided in `Chat` by a `when (roomId)`, so a later split finds every place.
- `RoomId` (sealed, `chat`): `Main`, or `Private(a, b)` with the two fingerprints.
- `CurrentRoom` (sealed, `chat`): where a user is, `Main` or `Private(room, other)`; `other` is the profile of the other person, as they appear now, for the prompt.
- `Conversation` (data class, `chat`): one private room as `/rooms` lists it: the other person as they appear now, and whether the user is in it.

**The local side**
- `Visit` (class, program, was `ClientSession`): one visit; joins the user to the connection and its `Terminal`, and decides when and why it ends. Command handling and writing move out.
- `VisitRegistry` (class, program, was `Sessions`): the node's visits by user; begins and ends them, and hands the events of `apply` to the visit on this node.
- `FloodGuard` and `EventLoop`: unchanged.
- `ssh`: unchanged; with `ClientSession` gone, "session" means only the SSH session.

## 11. Order of work
Each step is one pull request that passes `fullCheck`:
1. **Output** (done): `Notice`, `Placement`, `Prompt`, `Terminal.write`; the user sees the same as before.
2. **Commands** (done): `UserCommand`, one object per command; `/help` comes from the list.
3. **Renames** (done): `ClientSession` → `Visit`, `Sessions` → `VisitRegistry`.
4. **The chat as a state machine** (done): `ChatCommand`, a local `CommandLog`, the color in the command, replies as events.
5. **Rooms** (done), in several pull requests: `RoomId`, private rooms, `/msg` and `@` with the notice (done); `/go` with the history (done); `/leave` (`LeaveRoom`), `/delete`, `/rooms` and the limit on private rooms (done).

## Open for later
- **The deeper `ssh`:** a narrower contract for the loop.
- **Archive:** `#main` messages saved daily, compressed, and searchable.
- **Logging:** rethink once the threads are reconsidered.
- **Raft itself:** a library or our own, the link between nodes, snapshots and log compaction.
- **With Raft, a join is applied later:** `VisitRegistry.open` reads the user right after proposing the join, which only the local log allows; the visit must then wait for the applied join.
- **Command ids:** so that a command sent again after a leader change is applied once.
- **Users on other nodes:** their events must not pile up in this node's users, which no visit takes from.
