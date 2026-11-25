# Plan

Where sshc is going: the user stories, the rooms and private conversations, and running on three nodes. **Most of this is not built.** What runs today is told in [how-it-works.md](how-it-works.md), the commands in [commands.md](commands.md). Private conversations were built once and taken out in 2026-11, to start again from a simpler base; this keeps what they were for when rooms come back.

## User stories

What a user does and sees, one story a line; each part of the design must serve one. Stories 9 to 21 are not built today.

**Joining and talking**
1. Alice joins and is welcomed, and shown the last messages of `#main`; everyone in `#main` sees "alice joined".
2. Alice types `szia`: everyone in `#main` but her gets it; she gets only a new prompt.
3. Alice types `/nick bob` and the name is taken: only she gets "name 'bob' is taken".
4. Alice types `/nick ali`: `#main` shows "alice is now ali".
5. Alice types `/color red`: her nick is red everywhere, and only she gets "color set to red".
6. Alice types `//szia`: `/szia` goes to `#main`.
7. Alice just presses Enter: she gets a new prompt, nothing else happens.
8. Alice sends a line that is too long: the server cuts it at 1024 characters.

**Private conversations (not built)**
9. Alice types `@bob szia`: their room opens, Bob gets a notice ("alice wrote to you"), and Alice goes into the room: she leaves `#main` (whose users see "alice left"), her prompt is `@bob alice: `, and her next lines go to Bob.
10. Bob gets a notice for every private message, wherever he is, without its text; only in that room does he see the text, as a line that starts like his prompt: `@alice alice: szia` at Bob, `@bob alice: szia` at Alice.
11. Bob types `/go @alice`: he leaves `#main` ("bob left"), his prompt is `@alice bob: `, he gets the conversation's last messages, and his lines go there.
12. Bob types `/go #main`: he joins `#main` again ("bob joined"), his prompt goes back, he gets its last messages, and he stays in `@alice`.
13. While Alice is in a private room, she isn't in `#main`, so she gets nothing from it.
14. Alice types `@carol szia`, and Carol isn't logged in: only Alice gets "carol is not here".
15. Alice types `/leave @bob`: she is no longer in it, and Bob gets "alice left the conversation".
16. After that, Bob writes to Alice, or Alice types `/go @bob`: she is in it again; a message from Bob brings a notice as for a first one.
17. Alice types `/delete @bob`: the room is gone for both, and Bob gets "alice deleted the conversation".
18. Alice types `/go @bob` after it was deleted, or with no such conversation: only she gets "no conversation with bob".
19. Alice types `/rooms`: only she gets the list of her rooms, such as `#main`, `@bob`.
20. Alice opens too many private conversations (more than 10): only she gets "too many conversations".
21. Alice goes to a room that had more messages than it keeps: she sees only the last ones.

**Commands only for herself**
22. Alice types `/help`: only she gets the list of commands.
23. Alice types `/nick` without a name: only she gets "usage: /nick <name>".
24. Alice types `/foo`: only she gets "unknown command /foo, try /help".
25. Alice types `/width 60`: her lines wrap at 60 columns, and only she gets "width set to 60".
26. Alice types `/width` alone: her terminal sends its width, and at the next Enter only she gets "width set to 97".
27. Alice types `/rlwrap on`: her output comes the rlwrap way, and only she gets "rlwrap on".

**Leaving**
28. Alice types `/quit` or presses Ctrl-D: she leaves the chat, and the others get "alice left".
29. Alice's connection is lost: `#main` shows "alice left" once the server has noticed, which for a connection that just went silent takes about 90 seconds.
30. Alice logs in from another machine with the same key while the old connection is still open: only the new connection gets "you are already logged in, please try again in a minute" and closes; the old one carries on.

**Protections**
31. Alice sends too many messages: only she gets "too many messages"; if she goes on, she is dropped and `#main` shows "alice left". Every typed line counts, a command too.
32. Alice sends too much input at once: only she gets "disconnected: too much input", and `#main` shows "alice left".
33. Alice's client doesn't read and its output piles up: the server drops her, and `#main` shows "alice left".
34. Alice joins with a name holding control characters: only she gets "this name is not allowed", and her connection closes.
35. Alice joins with a name that is taken: only she gets "name 'alice' is taken, please connect with another one", and her connection closes.
36. The server is full: Alice's connection closes before the login, and only the log gets a line.
37. The server shuts down: everyone gets "server shutting down".

## Rooms and private conversations

**One user.** A person is one user, one instance per key fingerprint; their nick and color are the same in every room, and every room refers to that same user. A key that is in the chat already can't log in again. When a user leaves the chat, by `/quit`, a lost connection or a drop, they leave every room, and their private rooms close, so every private room has its two people in the chat.

**Rooms.** A room knows who is in it and has the rule for who gets what: everyone in it but the sender. Rooms only announce: someone joined, left, wrote, or changed their nick. The nick and the color are decided by the chat for the whole chat; a change of nick is announced in every room the user is in. Everyone starts in `#main`. What concerns only the user (replies to commands, errors) doesn't go through a room.

**Private conversations.** `@bob hi` or `/msg bob hi` opens a room for Alice and Bob, if there is none, sends `hi` in it, and takes Alice into it. Bob gets a notice for every message, wherever he is, saying only that one came and from whom. The room is identified by the two keys, so a change of nick doesn't break it. It lives while both are in the chat; when one leaves the chat, the room closes, and the other is told ("alice left the chat, so the conversation is closed").

**Commands.**
- `/go @bob` moves Alice into the conversation: her prompt shows it, its last messages are shown, and her lines go there. Going to a private room takes her out of `#main` ("alice left"); `/go #main` brings her back ("alice joined"). She stays in her private rooms.
- `/leave @bob` ends the conversation for Alice, and Bob is told. If Bob writes again, the same room opens again with Alice in it. When both have left, the room is gone.
- `/delete @bob` removes the room for both, and Bob is told.
- `/rooms` lists the user's rooms.

**What a line looks like.** A line from `#main` is `bob: hi`. A line from a private room starts like the prompt of whoever sees it: on Alice's screen `@bob alice: szia` and `@bob bob: hello`, on Bob's `@alice alice: szia` and `@alice bob: hello`. The prompt shows the room only in a private room (`@bob alice: `); in `#main` it is `alice: `.

**Limits.** Every room keeps a bounded number of its last messages (20). A user can be in at most 10 private rooms: opening one more, or going back to one left, is refused beyond that. The message limit covers `/msg` and `@` too.

**Later:** saving conversations, so they outlive both people leaving; configurable deletion.

## Three nodes

The server will run on three nodes kept in step by Raft. The chat already leaves room for it: it is a deterministic state machine, changed only by `ChatCommand`s that the program `propose`s to a `CommandLog`, which today applies them at once.
- **Replicated, the same on every node:** users (nick, color), the rooms (users, history), and who is logged in on which node.
- **Local, on the user's node:** the connection, the terminal, the visit, the events not shown yet, and the message limit.
- **Randomness and time come in the command,** decided by the node that proposes it (`Join(alice, color = red)`); the chat adds none.
- **One narrow border:** a node proposes a command, and the log hands commands back in order (`apply`). Later Raft does it after a majority, and the chat doesn't notice.
- **Replies are events:** a replicated command's reply arrives after the majority, so it goes above the typed line; the prompt never waits. Only local commands (`/help`, `/width`, `/rlwrap`, usage, unknown command) reply at the cursor.
- **A login on another node** is a replicated `Join`; the chat refuses it while the key is in the chat.
- **Drops** are replicated, so every node knows; the message limit stays local.
- **A node is lost:** the leader appends a `LeaveChat` for each user on it, so the others see "alice left".
- **A node is cut off:** until the leader declares it lost, its users get "not sent: the server is unavailable"; once it counts as lost, it drops its users ("server unavailable, please reconnect"), so they log in to a working node and the two views never clash.

## Open for later
- **Raft itself:** a library or our own, the link between nodes, snapshots and log compaction.
- **With Raft, a join is applied later:** `VisitRegistry.openOrNull` takes the `Admission` from the answer of `propose` and reads the user right after, which only the local log allows; the visit must then wait for the applied join. The same holds for the answer to `/nick`, which the command logs as soon as `propose` returns it.
- **Command ids:** so that a command sent again after a leader change is applied once.
- **Users on other nodes:** their events must not pile up in this node's users, which no visit takes from.
- **With more rooms,** what differs between them is decided in `Chat`, so a later split finds every place.
- **The deeper `ssh`:** a narrower contract for the loop.
- **Archive:** `#main` messages saved daily, compressed, and searchable.
