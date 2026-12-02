# Plan

Rooms, private conversations and three nodes. **Not built.** What runs today: [how-it-works.md](how-it-works.md).

## Rooms and private conversations

- A user is one per key, with the same nick and color in every room. Leaving the chat leaves every room and closes their private ones.
- A room knows who is in it and sends to everyone but the sender. Everyone starts in `#main`; replies to commands don't go through a room.
- `@bob hi` or `/msg bob hi` opens the private room of the two keys, sends there and takes the sender into it, out of `#main`.
- Bob gets a notice for every private message, without its text; only inside the room does he see it.
- A private line starts like the viewer's prompt: `@bob alice: szia`.
- `/go @bob`, `/go #main` move you; the room's last messages are shown.
- `/leave @bob` leaves it (Bob is told; writing again reopens it); `/delete @bob` removes it for both; `/rooms` lists them.
- Errors: "carol is not here", "no conversation with bob", "too many conversations" (over 10).
- Rooms keep 20 messages; the message limit covers `/msg` and `@`.
- Later: saved conversations.

## Three nodes

The chat is deterministic and changed only by the `ChatCommand`s given to `Chat.apply`, which applies them at once today. With Raft another `Chat` stands before it and applies them after a majority.

- **Replicated:** users, rooms, who is logged in where.
- **Local:** connection, terminal, visit, message limit.
- Randomness and time come in the command.
- A command's reply arrives as an event after the majority; only local commands answer at the cursor.
- The prompt comes at once, and success isn't signalled. Only a command waiting over 300 ms for the majority gets `* waiting: <line>` above the typed line, and then `* sent: <line>` or `* not confirmed: <line>`, as a cut-off node can't know whether it went through.
- A lost node: the leader appends `LeaveChat` for its users. A cut-off node drops its users, and that closes their connections.

## Open

- Raft itself: library or own, node links, snapshots.
- Only `ParsedLine.ForChat` goes through Raft; `ParsedLine.Local` is answered at once on the node.
- `Doorman.admitOrNull` takes the chat's answer to a join right after applying it, and `Visit` takes the answers to a line before its prompt (`ChatEvents.takeFor`); with a majority to wait for, both must wait for the event.
- The prompt after `/nick`: the new nick at once if the node's own state says it is free and allowed, else the old one. Two users asking for one nick at the same moment: the second is told it is taken, and its prompt is right again after the next Enter.
- Command ids, so a resent command applies once.
- Events of users on other nodes must not pile up.
- With more rooms, what differs is decided in `Chat`.
- An archive of `#main`.
