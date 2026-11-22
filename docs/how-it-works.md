# How sshc works

This is the story of the program: what its parts are, who decides what, and what happens, step by step, when a person joins, writes, and leaves. It names the parts but shows no code. The contracts of the modules are in [chat/README.md](../chat/README.md), [terminal/README.md](../terminal/README.md) and [ssh/README.md](../ssh/README.md), and every libssh call in order is in [architecture.md](architecture.md). Where this is going is in [design.md](design.md) and [rooms.md](rooms.md).

When a change makes one of these stories untrue, the change fixes the story.

## The parts

The program is three modules and the program itself, and each knows one thing.

- **ssh** knows everything SSH. It listens, lets clients in up to the connection limit, runs their logins with the rules a public server needs, and counts every connection. It hands over each connection once its login is done: who logged in, the bytes they send, the output that waits for room in their window, and how the connection ends. It knows nothing about the chat.
- **terminal** knows one person's screen and keyboard. Bytes come in, whole lines go out; text goes in, and comes out above the line being typed, wrapped to the width, or the rlwrap way. `/width` and `/rlwrap` are its own commands. It knows nothing about the chat or SSH.
- **chat** knows the chat. It lets people in as users, one object per person that the rooms hold too, and holds the rules for the whole chat: which name is allowed, whether a nick is free, which colors exist. Each room knows who is in it and who gets what: `#main`, which everyone joins, and the private rooms of two. What happens to a user is an event. It knows nothing about SSH or terminals.
- **The program** puts the three together and keeps the server safe. It runs the one loop, holds one visit per connection, decides how many messages a person may send, and writes the log.

The same person is seen at three levels. To `ssh` they are a **connection**, which lives as long as the network link. To the program they are a **visit**, which joins that connection to a terminal and to a user, and lives as long as the connection. To the chat they are a **user**.

The word **client** means only the program on the other end, such as OpenSSH; the **client's IP** is the address that program connects from.

## Who decides what

- **The room** decides who gets an event: only its members who are in it now, as their current room. A message goes to everyone in it but its sender; a join to everyone else; a departure or a change of nick to everyone. It also keeps its last 20 messages.
- **The chat** decides about names and colors for the whole chat, who a private message is for and whether they are logged in, and gives a user the events meant only for them: "this nick is taken", "unknown color", "color set", "bob is not here".
- **The terminal** decides how text looks on one screen, and what a line is.
- **ssh** decides everything about the login and the connection: its rules, its limits, the order libssh reports things in, and the steps of a quit.
- **The program** decides how many connections the server holds (its command line), how many messages a person may send (`FloodGuard`), and when a visit ends and why. It answers the commands that concern only the person: `/help`, a misused or unknown command. It writes the log, on its own thread, as writing to stdout can block.
- **The loop** decides only when: which visit is served in which round. It knows no rules.

## A person joins

1. Alice runs `ssh -T -p 2222 alice@server`. The program's loop is waiting; the new connection wakes it.
2. The firewall has already let Alice's connection through: it allows at most 16 from one address, and from one address 20 new ones at once, then one every 5 seconds ([nftables.md](nftables.md)). The module `ssh` lets her in if it holds fewer than 256 connections (or what the server was started with). Logins in progress count too: a client holds a socket before it has proved anything. The rate is there so that one address can't keep opening logins, nor flood the room with arrivals by reconnecting.
3. The login runs inside `ssh`, over as many rounds as it takes: the key exchange, then authentication with a public key only (passwords are refused), then a session channel and a shell. A pty request is refused, so Alice's terminal stays in line mode and sends whole lines. The login has 60 seconds and at most 20 attempts with a key. When Alice's key is proved, the program writes a `Connect` line to the log.
4. When the login is done, `ssh` hands over Alice's connection. If she typed something before this moment, it has kept it.
5. The program checks her SSH user name first, by the chat's rule for names, before it asks the chat for anything. A name with anything a terminal could act on, or that could fake or reorder a line (control characters, line separators, bidi overrides), only comes from a client that means harm, as OpenSSH itself refuses them: Alice would be told "this name is not allowed", get exit status 1, and be thrown out with `Drop;INVALID_NAME` in the log. She never joined, so nobody else hears of it.
6. The name is fine. The program proposes a `Join` command, with a color it picked for her and an id for this join; today the log applies it at once. If the chat already has a user for Alice's key, she gets that one back: see "A person logs in again". Otherwise the chat makes Alice a user. Her nick is the name, tidied: spaces around it go, a leading `*` goes, as it would pass for a server notice, it's cut to 24 characters, and an empty one becomes `guest-` and the start of her key's fingerprint. If the nick is taken in the chat, it becomes `alice-2`. A `/nick` later goes through the same, and anything a terminal could act on is removed from it. So are the invisible characters (a zero-width space, a soft hyphen, direction marks): they would make `alice` and `alice` with one of them two nicks that look the same, so the second one is `alice-2`, and one in front of a `*` would hide it from the rule above. They stay in messages, where a zero-width joiner holds an emoji together. Letters that only look alike, such as a Cyrillic а for a Latin one, still get through: that's an open task.
7. The chat welcomes her, and the room tells everyone else "alice joined". The program makes her a visit, with her connection, a new terminal and her user. Her terminal shows the welcome, followed by her prompt with the nick she ended up with: `alice: `, or `alice-2: `.

## A message travels

Alice types `hi` and presses Enter. Bob is in the room too.

1. Alice's terminal sends the whole line. Inside the loop's wait, libssh hands the bytes to Alice's connection, which only stores them and signals the loop that Alice has input.
2. In the next round, the loop serves the visits that signalled input. Alice's visit takes her bytes from her connection and gives them to her terminal, which makes whole lines out of them. `/width`, `/rlwrap` and the terminal's own answers stop there.
3. The visit asks the program's command list what the line is: a message, not a command. For a message it asks the `FloodGuard` whether Alice may send one more: 8 at once, then one a second, counted for her key, so logging in again doesn't start her afresh.
4. The visit proposes the message as a `Say` command, the chat applies it, and the room's rule says it's for everyone but Alice, so Bob's user gets a "said" event, which signals the loop. Alice's terminal writes her a new prompt.
5. Still in the same round, after the input, the loop serves the users with events. Bob's visit turns the event into text, `alice: hi` in Alice's color, and his terminal puts it above the line Bob may be typing, which moves down with his cursor. The server never sees that line: in line mode Bob's own terminal holds it and echoes his keys. So the terminal doesn't redraw it; it sends codes that open an empty row above the cursor's line, write there, and put the cursor back, whatever the line holds. (With `/rlwrap on`, `rlwrap` holds the line instead and draws it again after a fresh prompt.)
6. Bob's visit has his connection send the text, as much as Bob's window takes. What doesn't fit waits for the next round.

Alice's input is served before the events on purpose: so whatever she caused reaches the others in the same round.

## A private message travels

Alice types `@bob szia`. Bob and Carol are in `#main` too.

1. Alice's line reaches her visit as any line does. The program's command list reads `@bob szia` as `/msg bob szia`, and it counts against her message limit like a message.
2. The visit proposes a `SayTo` command with the nick `bob` and the text. The chat looks for a user called `bob`, in any case. If there is none, only Alice gets "bob is not here"; if it is herself, only she gets "you can't write to yourself".
3. Bob is there. The chat finds the private room of the two, named by their keys, or opens it with both in it, without a line to anyone.
4. The chat keeps the message in the room's history. If Bob is in that room now, his user gets a "said" event that holds the other person as he sees them, Alice, and he sees `@alice alice: titok`: the line starts as Bob's own prompt does, `@alice bob: `, with the one who said it in place of his nick. If he is elsewhere, his user gets a "private notice" event with Alice's profile and no text. From here it goes as any event: `* @alice wrote to you` above the line Bob may be typing.
5. Then Alice goes into the room, as `/go @bob` would take her, unless she is in it already or the limit on rooms refused the line: she leaves `#main`, so Bob, if he is there, and Carol see "alice left", and her terminal shows `* you are in @bob`, the room's last lines, the one she just sent among them, and the prompt `@bob alice: `. Carol gets nothing of the line itself.

## A person goes to a private room

Bob saw `* @alice wrote to you` and types `/go @alice`. Carol is in `#main`.

1. The command list reads `/go @alice`, which counts against his message limit, as what it does reaches others. The visit proposes `GoToPrivate` with the nick `alice`.
2. The chat looks for a user called `alice`. If nobody is, Bob alone gets "alice is not here"; if there is no room of the two yet, "no conversation with alice". Otherwise Bob is in the room again if he had left it.
3. Bob leaves `#main`: Carol and the others in it see "bob left". His current room, held by his user, becomes the private room, together with Alice's profile for his prompt.
4. His user gets "went to @alice", then the room's last 20 messages as "said" events. His terminal shows `* you are in @alice` and `@alice alice: titok` above the line he types, and the prompt is `@alice bob: `, the room being part of it. The room keeps each line as its sender sees it, and shows it to each person with the other one in front. His lines go to that room from now on, and from `#main` he gets nothing.

`/go #main` is the way back: Bob joins `#main` again, the others see "bob joined", and he gets its last messages. He stays a member of the private room, so Alice's next message there brings him a notice again. A user's current room stays when they log in again, as it is theirs, not the connection's.

## A person leaves a private room, or deletes it

Alice types `/leave @bob`. Bob is in the room too; Carol is in `#main`.

1. The command list reads it as a message for the limit and proposes `LeaveRoom` with the nick `bob`. The chat finds the room as it does for `/go`, with the same answers if there is none ("bob is not here", "no conversation with bob"); a user who already left has none either.
2. Alice stops belonging to the room, and gets "you left the conversation". Bob, who still belongs to it, gets "alice left the conversation", wherever he is. If Alice was in the room, she is back in `#main`: the others there see "alice joined", and she gets its last messages.
3. If nobody belongs to the room any more, it is gone. Otherwise it stays for Bob, and a line from him opens it again with Alice in it, as a first message does, with a notice for her; `/go @bob` takes her back too.

`/delete @bob` goes the same way, except that the room is removed for both at once: whoever was in it is back in `#main`, Bob, if he belonged to it, is told "alice deleted the conversation", and what it held is gone. A later message opens a new, empty room.

When a person leaves the chat, by a quit, a lost connection or a drop, `#main` tells everyone "alice left", and each private room of hers closes, the ones she had left too: whoever still belongs to the room is told "alice left the chat, so the conversation is closed", and, if they were in it, is back in `#main` with its last messages. So every private room has its two people in the chat, and can be reached by their nicks. A new login that takes over a connection the server hasn't noticed is dead keeps the rooms, as the user never left.

`/rooms` is a command like the others, so its answer is an event: Alice gets the list of the rooms she belongs to, `#main` and each private room, with the one she is in marked.

A user may belong to at most 10 private rooms. Opening a new one, or going back to one left, is refused beyond that, and only the user is told; a room someone else opens with them is not refused, as it isn't their doing.

## A person logs in again

Alice's laptop slept, and she connects again before the server has noticed that her old connection is gone. Or she simply opens a second window. She logs in with the same key, so to the chat she is the same person: there is one user per key.

1. Her login runs as any other, and her name is checked the same way. A name a terminal could act on is refused, and her old visit stays as it was.
2. The chat finds the user for her key and gives it back. Her nick and her color stay, whatever name she logged in with this time, and only she is welcomed: the room hears nothing.
3. The program sees that this user already has a visit. The new login wins: the old visit tells its client "logged in from elsewhere", sends what it can, and closes without an exit status. Its user doesn't leave the chat, so nobody sees Alice leave or join. Nothing goes to the log as a drop either, as she broke no rule; the new login's `Connect` line is there as always.
4. The program makes her a new visit, with the new connection, a new terminal and the same user. What happened to her meanwhile waits in her user, and comes out after the welcome. The terminal is new, so `/width` and `/rlwrap` are back to what they are at first.

If Alice quit first and comes back within the moment her old connection takes to close, she has already left the chat: she joins as a new user, and the room hears it as usual. If her connection was lost, the program keeps her user for the grace period, so that she can come back to it even after the server has noticed; the leave that is then proposed for her old visit does nothing, as it carries the id of her old join and the chat lets go of nobody for it.

## A person leaves

**Alice quits** with `/quit` or Ctrl-D. `/quit` is a line like any other. Ctrl-D isn't text: it ends her terminal's input, which OpenSSH sends as the end of the channel's input; her connection reports that after any bytes that came before it, and her visit takes it as a quit. Either way her user leaves the chat: every room she belongs to tells those who are in it "alice left", `#main` and the private rooms alike. A private room both have left is gone. Once her last output is out, her connection quits the way OpenSSH expects: it tells the client exit status 0, that nothing more comes, and asks it to close. The client closes within a moment; if it doesn't, the connection ends after 2 seconds anyway. Then the program closes her visit.

**Alice's connection is lost**, because her laptop slept or the network went away. When the connection is closed or reset, libssh tells at once and the program serves her visit in the same round, with no timer. Before the program writes to anyone it reads what is waiting on all the sessions, without waiting, because a write would otherwise fail another, innocent session while Alice's end is still unread (see `architecture.md`). When it just goes silent, nothing signals this to the program, so the kernel is asked to: every accepted socket has keepalive on, so a peer that stays silent for 60 seconds gets three checks, 10 seconds apart, and a connection with data that stays unacknowledged for 90 seconds fails; either way a vanished peer fails the socket in about 90 seconds, and the program is expected to notice that the way it does a close (a socket failed by keepalive has not been measured yet; see `architecture.md`). When Alice's connection has ended, the program closes her visit, but her user stays in the chat for a grace period of 30 seconds, as she may come back: the others still see her, and what is said to her waits in her user. If she logs in again with the same key within it, she carries on as in "A person logs in again", with her rooms and what she missed. If she doesn't, her user leaves when it is over: the room tells everyone "alice left", and her private rooms close. This is only for a lost connection: a quit, Ctrl-D and a drop leave at once. A connection that died without any sign is therefore noticed after about 90 seconds, and its user leaves about 30 seconds later.

**Alice is thrown out** for breaking a rule. She is told why first, where there's something to tell: too many messages, too much input. Her user leaves the chat, which tells everyone "alice left", just as for a quit. The program writes a `Drop` line with the reason to the log, and closes her visit without an exit status.

**The server shuts down** on Ctrl-C or SIGTERM. Every person is told "server shutting down", and every visit is closed without an exit status. What exit code OpenSSH then shows its user isn't pinned down by a test yet.

## The three limits

| | Too many messages | Too much input | Not reading |
|---|---|---|---|
| What is counted | lines that would reach the room | bytes received and not yet handled | bytes waiting to be sent |
| The limit | 8 at once, then one a second | 64 KiB | 256 KiB |
| What happens first | that one message isn't sent, and the person is told so; they stay | the person is told and thrown out | the person is thrown out |
| Thrown out | only after 100 refused in a row (`FLOODING`) | at once (`INPUT_OVERFLOW`) | at once (`NOT_READING`) |
| Whose rule | the program's `FloodGuard`, one rule for everyone, counted for each key (or each visit, as a parameter) | the store is `ssh`'s; the visit ends for it, and the program logs it | the store is `ssh`'s; the visit ends for it, and the program logs it |

The "not reading" limit counts only what waits in the server. The client's own window comes first: output goes into it up to the size the client chose (2 MiB for the libssh test client), and a client that never reads is thrown out only after about that much and the 256 KiB more. The window can't be counted too: clients tell the server what they took in only now and then, and a libssh client that reads everything still shows 1.1 MiB as untaken ([progress.md](progress.md)).

A person pasting 20 lines sees 8 of them go out and "too many messages, this one was not sent" for the rest, and stays in. A script that sends 10 MB at once is thrown out for too much input.

## Why one loop

There is one loop for the whole chat, however many rooms there are.

- **libssh wants one thread.** Every SSH session, and the wait itself, belongs to the loop's thread, so nothing needs a lock. With a loop per room, a person changing rooms would have to move their SSH connection to another thread.
- **Some events cross rooms**, such as a shutdown notice, and with several loops each of them would need queues between threads.
- **One thread has been enough so far.** With 200 users, each writing every 5 seconds on average (the most the message limit lets through), the reactor thread was at 11.5% of one core and 95% of the deliveries took under 20 ms, on loopback. Above that size, and on a real network, it is not measured; see [load-run.md](load-run.md#comparing-the-two-timings).

Only something that blocks gets a thread of its own: stdout, which the log thread writes to, so that a slow terminal can't stop the chat.
