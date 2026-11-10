# How sshc will work

This is the target structure told as stories: its parts, who decides what, and what happens when a person connects, writes, logs in again, and leaves. It is not today's program, which [how-it-works.md](how-it-works.md) tells. The classes are drawn in [classes.md](classes.md), under "TARGET"; their names are proposals until decided.

## The parts

The program is four parts, and each knows one thing.

- **ssh** knows everything SSH. It listens, lets clients in, runs their logins with the rules a public server needs, and keeps one count of every connection by IP address. It hands over each connection once its login is done: who logged in (`username`, `fingerprint`, `clientIp`), the bytes they send, the output that waits for room in their window, and how the connection ends. It knows nothing about the chat.
- **terminal** knows one person's screen and keyboard. Bytes come in, whole lines go out; text goes in, and comes out above the line being typed, wrapped to the width, or the rlwrap way. `/width` and `/rlwrap` are its own commands. It knows nothing about the chat or SSH.
- **chat** knows the chat. The chat knows its members by the fingerprint of their key, one member per key, and the rules for the whole chat: which name is allowed, whether a nick is free, which colors exist. A room knows who is in it and who gets what. Everything a member sees is an event, replies to their own commands included. It knows nothing about SSH or terminals.
- **The program** puts the three together and keeps the server safe. It runs the one loop, holds one session per connection, decides who may connect and how many messages a person may send, and writes the log.

The same person is seen at three levels. To `ssh` they are a **connection**, which lives as long as the network link. To the program they are a **session**, which joins that connection to a terminal and to a member, and lives as long as the connection. To the chat they are a **member**, the person, who outlives any one connection.

## Who decides what

- **The room** decides who gets an event: a message goes to everyone in the room but its sender; a join, a departure or a change of nick to everyone.
- **The chat** decides about names and colors for the whole chat, and gives a member the events meant only for them: "this nick is taken", the help text, an unknown command.
- **The terminal** decides how text looks on one screen, and what a line is.
- **ssh** decides everything about the login and the connection: its rules, its limits, the order libssh reports things in, and the steps of a quit.
- **The program** decides who may connect (`Admission`), how many messages a person may send (`FloodGuard`), and when a session ends and why. It also writes the log (`ServerLog`), on its own thread, as writing to stdout can block.
- **The loop** decides only when: which session is served in which round. It knows no rules.

## A person connects

1. Alice runs `ssh -T -p 2222 alice@server`. The loop waits in `SshServer.poll`, which wakes for her.
2. `ssh` asks the program's `Admission` whether she may start, and gives it the counts from its one table of connections: how many there are, and how many come from her address.
3. `ssh` runs her login: the key exchange, a public key only, a session channel and a shell, no pty, in 60 seconds and at most 20 attempts. When her key is proved, it tells the program's `ServerLog`, which writes the `Connect` line.
4. The next `poll` returns Alice's connection as a new one.
5. `Sessions.open` asks the chat to let her in. The chat checks her name. A name with anything a terminal could act on is refused: Alice is told why, her connection closes with exit status 1, and the log gets `Drop;INVALID_NAME`.
6. Her name is fine. The chat finds the member for her key, or makes a new one with her nick tidied and made unique, and a color. The program makes her a `ClientSession`, with her connection, a new terminal and her member.
7. Her member enters `#main`. The room tells everyone else she joined, and the chat gives her the welcome. Her terminal shows it, with her prompt.

## A message travels

Alice types `hi` and presses Enter. Bob is in the room too.

1. Her terminal sends the whole line. Inside the loop's wait, libssh hands the bytes to `ssh`, which stores them and notes that Alice's connection has input.
2. `poll` returns her connection among those with input. Her session takes the bytes with `read()` and gives them to her terminal, which makes whole lines out of them. `/width`, `/rlwrap` and the terminal's own answers stop there.
3. The session gives the line to the `CommandParser`, which says it's a message, not a command.
4. For a message, the session asks the `FloodGuard`, which counts by Alice's fingerprint: she may send 8 at once, then one a second.
5. The session gives it to the chat, and the room's rule says it's for everyone but Alice. Bob's member gets a "said" event, and signals the loop.
6. In the same round, after the input, the loop serves the sessions whose members have events. Bob's session has `ChatView` turn the event into styled text, his terminal puts it above the line he may be typing, and it goes into his connection's output.
7. Only now, outside the handling of input, each session sends what its window takes. Sending can run libssh's poll, so it never happens while input is being handled.

## A person logs in again

Alice's laptop slept, and she connects again before the server has noticed. The new login wins: her old session closes with "logged in from elsewhere", and the chat finds the same member by her key. Her nick, her rooms and her conversations stay; she gets a new terminal, and nobody else sees her leave or join.

## A person leaves

- **Alice quits** with `/quit` or Ctrl-D, which reaches the server as the end of her input. Her session tells her connection to quit: exit status 0, the end of output, and a request to close. `ssh` gives the client 2 seconds to close; then the connection has ended either way. Her member leaves every room, and everyone hears it.
- **Her connection is lost.** Nothing signals this, so every 500 ms the loop has each session check whether its connection has ended. When Alice's has, her member leaves every room.
- **She breaks a rule:** too many messages in a row, too much input, or output she doesn't read. She is told why where there's something to tell, her member leaves every room, and the log gets a `Drop` line with the reason.
- **The server shuts down.** Every session tells its person "server shutting down" and closes.

## The protections, each in one place

- **Who may connect:** the program's `Admission`, with the counts of `ssh`'s one table: at most 256 connections, 16 from one address, and 20 new ones from an address at once, then one every 5 seconds.
- **The login's limits:** `ssh`: a public key only, 60 seconds, 20 attempts, 16 SSH messages a round, no pty.
- **The connection's stores:** `ssh`: at most 64 KiB of unhandled input and 256 KiB of unsent output. A full store ends the session.
- **The name:** the chat's `NickPolicy`: what a terminal could act on is refused, the nick is tidied, and it's unique in the whole chat.
- **How many messages:** the program's `FloodGuard`, one rule for everyone, with a counter per fingerprint, so a new login doesn't reset it.

## Why one loop

There is one loop, on one thread, for the whole server, however many rooms there will be. libssh wants every session and the shared wait used from one thread, so nothing needs a lock. Some events cross rooms, such as a shutdown notice. And one thread has been enough so far: a load run with 60 users kept 95% of the deliveries under 7 ms. Only the log has a thread of its own, because writing to stdout can block.
