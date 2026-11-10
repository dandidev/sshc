# How sshc works

This is the story of the program: what its parts are, who decides what, and what happens, step by step, when a user joins, writes, and leaves. It names the parts but shows no code. The contracts of the modules are in [chat/README.md](../chat/README.md) and [ssh/README.md](../ssh/README.md), and every libssh call in order is in [architecture.md](architecture.md).

When a change makes one of these stories untrue, the change fixes the story.

## The parts

- **The chat** is the whole: its room, and the way in. Later it can hold several rooms.
- **A room** is a place in the chat. It knows who is in it, and it has the rules: who sees what, whose message goes to whom, and that no two users share a nick.
- **A user** is a person in the chat: a nick, a color, a key that identifies them, and the events they haven't seen yet.
- **An event** is something that happened: someone joined, wrote, changed their nick, or left. An event says what happened, not how it looks.
- **A connection** is how a user's bytes reach the server and go back. Today it's SSH, but the chat doesn't know that.
- **The reactor** is the program's one loop on one thread. It waits until something happens, then lets each part do its work, in a fixed order.

A person is **one user**, in the chat: the nick and color, the room, what they haven't seen, the commands they type, and when and why they go. The room holds that very user, and so does the reactor. The user reaches the outside only through **their connection**: bytes in, bytes out, a quit, an end. The module `ssh` sees only that connection, not who the person is in the chat. **The program** lets each person who logged in into the chat over their connection, and logs and closes them when they leave. [rooms.md](rooms.md) describes where this is going.

The word **client** means only the program on the other end, such as OpenSSH; the **client's IP** is the address that program connects from.

## Who decides what

- **The room** decides who sees an event. A message goes to everyone but its sender; a join or a departure to everyone; "this nick is taken" only to the one who asked.
- **The user** decides what a typed line is: a message for the room, or a command such as `/nick` or `/help`. Before a message reaches the room, it checks the program's message limit, and it decides when refused messages in a row make a user flooding. It also turns events into text for a terminal: colors, the prompt, and putting new messages above the line being typed. And it decides when it has to go, and why: a quit, a lost connection, a broken rule.
- **The module `ssh`** decides everything SSH: the login and its rules, the order libssh reports things in, how much the client's window takes, and the steps of a quit.
- **The chat** decides whether a name is allowed.
- **The program** decides who may connect and how many messages a user may send (the user checks it). It also writes the log.
- **The reactor** decides only when: which user is served in which round. It knows no rules and no rooms.

## A user joins

1. Alice runs `ssh -T -p 2222 alice@server`. The program's reactor is waiting; the new connection wakes it.
2. The module `ssh` asks the program whether a connection from Alice's address may start. The program allows at most 256 connections (or what the server was started with), at most 16 from one address, and from one address 20 new ones at once, then one every 5 seconds. Logins in progress count too: a client holds a socket before it has proved anything. The rate is there so that one address can't keep opening logins, nor flood the room with arrivals by reconnecting.
3. The login runs inside `ssh`, over as many rounds as it takes: the key exchange, then authentication with a public key only (passwords are refused), then a session channel and a shell. A pty request is refused, so Alice's terminal stays in line mode and sends whole lines. The login has 60 seconds and at most 20 attempts with a key. When Alice's key is proved, the program writes a `Connect` line to the log.
4. When the login is done, `ssh` hands over Alice's connection. If she typed something before this moment, it has kept it.
5. The program asks the chat to let Alice in, over her connection. The chat checks her SSH user name first. A name with anything a terminal could act on, or that could fake or reorder a line (control characters, line separators, bidi overrides), only comes from a client that means harm, as OpenSSH itself refuses them: Alice would be told "this name is not allowed", get exit status 1, and be thrown out with `Drop;INVALID_NAME` in the log. She never joined, so nobody else hears of it.
6. The name is fine, so the chat makes Alice a user. Her nick is the name, tidied: spaces around it go, a leading `*` goes, as it would pass for a server notice, it's cut to 24 characters, and an empty one becomes `guest-` and the start of her key's fingerprint. A `/nick` later goes through the same, and anything a terminal could act on is removed from it. Characters that only look alike, such as a zero-width space, still get through: that's an open task.
7. Alice's user joins the room. If her nick is taken, the room makes it `alice-2`. The room tells everyone else "alice joined", and Alice gets the welcome, followed by her prompt with the nick she ended up with: `alice: `, or `alice-2: `.

## A message travels

Alice types `hi` and presses Enter. Bob is in the room too.

1. Alice's terminal sends the whole line. Inside the reactor's wait, libssh hands the bytes to Alice's connection, which only stores them and signals the reactor that Alice has input.
2. In the next round, the reactor serves the users who signalled input. Alice's user takes her bytes from her connection.
3. The user reads a whole line, sees that it's a message, not a command, and asks the program whether Alice may send one more: she may send 8 at once, then one a second.
4. The user gives the message to the room. The room's rule says it's for everyone but Alice, so it puts a "said" event in Bob's events. That signals the reactor that Bob has events. Alice gets a new prompt.
5. Still in the same round, after the input, the reactor serves the users with events. Bob's user turns the event into text, `alice: hi` in Alice's color, and puts it above the line Bob may be typing, which moves down with his cursor. The server never sees that line: in line mode Bob's own terminal holds it and echoes his keys. So the user doesn't redraw it; it sends terminal codes that open an empty row above the cursor's line, write there, and put the cursor back, whatever the line holds. (With `/rlwrap on`, `rlwrap` holds the line instead and draws it again after a fresh prompt.)
6. Bob's user has his connection send the text, as much as Bob's window takes. What doesn't fit waits for the next round.

Alice's input is served before the events on purpose: so whatever she caused reaches the others in the same round.

## A user leaves

**Alice quits** with `/quit` or Ctrl-D. `/quit` is a line like any other. Ctrl-D isn't text: it ends her terminal's input, which OpenSSH sends as the end of the channel's input; her connection reports that after any bytes that came before it, and her user takes it as a quit. Either way her user marks that she's done, and the room tells everyone "alice left". Once her last output is out, her connection quits the way OpenSSH expects: it tells the client exit status 0, that nothing more comes, and asks it to close. The client closes within a moment; if it doesn't, the connection ends after 2 seconds anyway. Then her user has left, and the program closes it, and with it her connection.

**Alice's connection is lost**, because her laptop slept or the network went away. Nothing signals this, so every 500 ms the reactor's housekeeping asks each connection whether it has ended. When Alice's has, her user leaves, the room tells everyone "alice left", and the program closes her user.

**Alice is thrown out** for breaking a rule. She is told why first, where there's something to tell: too many messages, too much input. Her user leaves the room, which tells everyone "alice left", just as for a quit, and says why it left. The program writes a `Drop` line with that reason to the log, and closes her user without an exit status.

**The server shuts down** on Ctrl-C or SIGTERM. Every user is told "server shutting down", and every connection is closed without an exit status. What exit code OpenSSH then shows its user isn't pinned down by a test yet.

## The three limits

| | Too many messages | Too much input | Not reading |
|---|---|---|---|
| What is counted | lines that would reach the room | bytes received and not yet handled | bytes waiting to be sent |
| The limit | 8 at once, then one a second | 64 KiB | 256 KiB |
| What happens first | that one message isn't sent, and the user is told so; they stay | the user is told and thrown out | the user is thrown out |
| Thrown out | only after 100 refused in a row (`FLOODING`) | at once (`INPUT_OVERFLOW`) | at once (`NOT_READING`) |
| Whose rule | the rate is the program's; the user checks it before a line reaches the room, and decides when it's flooding | the store is `ssh`'s; the user leaves for it, and the program logs it | the store is `ssh`'s; the user leaves for it, and the program logs it |

A person pasting 20 lines sees 8 of them go out and "too many messages, this one was not sent" for the rest, and stays in. A script that sends 10 MB at once is thrown out for too much input.

## Why one reactor

There is one reactor for the whole chat, however many rooms there will be.

- **libssh wants one thread.** Every SSH session, and the wait itself, belongs to the reactor's thread, so nothing needs a lock. With a reactor per room, a user changing rooms would have to move their SSH connection to another thread.
- **Some events cross rooms**, such as a shutdown notice, and with several reactors each of them would need queues between threads.
- **One thread has been enough so far.** A load run with 60 users, at about 20 messages a minute, kept 95% of the deliveries under 7 ms, with the server's CPU at 0.3% on average. That says the loop isn't the limit at that size; it doesn't show 256 users or heavy traffic. A load test with many users is still an open task, and only it can tell whether one thread holds up there.

Only something that blocks gets a thread of its own: stdout, which the log thread writes to, so that a slow terminal can't stop the chat.
