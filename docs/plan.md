# Plan

Rooms, private conversations and three nodes. **Not built.** What runs today: [how-it-works.md](how-it-works.md).

## Rooms and private conversations

- A user is one per key, with the same nick and color in every room. Leaving the club leaves every room and closes their private ones.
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

The club is deterministic and changed only by the `ClubCommand`s given to `Club.apply`, which applies them at once today. With Raft another `Club` stands before it and applies them after a majority.

- **Replicated:** users, rooms, who is logged in where.
- **Local:** connection, terminal, visit, message limit.
- Randomness and time come in the command.
- A command's reply arrives as an event after the majority; only local commands answer at the cursor.
- The prompt comes at once, and success isn't signalled. Only a command waiting over 300 ms for the majority gets `* waiting: <line>` above the typed line, and then `* sent: <line>`.
- The club answers every command, a message too, so that the node knows it went through.
- A command unanswered after 10 s gets `* not confirmed: <line>`, as the node can't know whether it went through or will; the node then gives up and drops all its users, those who only read too.
- Built for a join, which waits for the answer of a club that doesn't give it at once. A join waits for the majority: until the welcome the person only waits. Over 300 ms they get `* waiting to join`; after about 10 s `* could not join, try again later`, and the connection is closed, so that waiting logins don't pile up.
- Someone who goes while their join waits is sent a `LeaveClub`, so that they don't stay in the club afterwards.
- A lost node: the leader appends `LeaveClub` for its users. A cut-off node drops its users, and that closes their connections.

## Open

- Raft itself: library or own, node links, snapshots.
- How a node notices that it is cut off while no command of its users waits.
- Only `ParsedLine.ForClub` goes through Raft; `ParsedLine.Local` is answered at once on the node.
- A `Butler` takes the answers to a line before its prompt; with a majority to wait for, it must wait for the event.
- The prompt after `/nick`: the new nick at once if the node's own state says it is free and allowed, else the old one. Two users asking for one nick at the same moment: the second is told it is taken, and its prompt is right again after the next Enter.
- Command ids, so a resent command applies once.
- Events of users on other nodes must not pile up.
- With more rooms, what differs is decided in `Club`.
- An archive of `#main`.
