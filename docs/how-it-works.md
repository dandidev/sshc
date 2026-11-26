# How sshc works

This is the story of the program: what its parts are, who decides what, and what happens, step by step, when a person joins, writes, and leaves. It names the parts but shows no code. The contracts of the modules are in [chat/README.md](../chat/README.md), [terminal/README.md](../terminal/README.md) and [ssh/README.md](../ssh/README.md), and every libssh call in order is in [architecture.md](architecture.md). Where this is going is in [plan.md](plan.md).

When a change makes one of these stories untrue, the change fixes the story.

## The parts

The program is four modules and the program itself, and each knows one thing.

- **ssh** knows everything SSH. It listens, lets clients in up to the connection limit, runs their logins with the rules a public server needs, and counts every connection. It hands over each connection once its login is done: who logged in, the bytes they send, the output that waits for room in their window, and how the connection ends. It knows nothing about the chat.
- **terminal** knows one person's screen and keyboard. Bytes come in, whole lines go out; text goes in, and comes out above the line being typed, wrapped to the width, or the rlwrap way. `/width` and `/rlwrap` are its own commands. It knows nothing about the chat or SSH.
- **chat** knows the chat. It lets people in as users, one object per person that the room holds too, and holds the rules for the whole chat: which name is allowed, whether a nick is free, which colors exist. Its one room, `#main`, knows who is in it and who gets what. What happens to a user is an event. It knows nothing about SSH or terminals.
- **log** is the one log of the process: it takes a text, adds the time and the level, and writes it from a thread of its own. It knows nothing about what it is told.
- **The program** puts them together and keeps the server safe. It runs the one loop, holds one visit per connection, decides how many messages a person may send, and logs what happens.

The same person is seen at three levels. To `ssh` they are a **connection**, which lives as long as the network link. To the program they are a **visit**, which joins that connection to a terminal and to a user, and lives as long as the connection. To the chat they are a **user**.

The word **client** means only the program on the other end, such as OpenSSH; the **client's IP** is the address that program connects from.

## Who decides what

- **The room** decides who gets an event: the users in it. A message goes to everyone in it but its sender; a join to everyone else; a departure or a change of nick to everyone. It also keeps its last 20 messages, which it shows to whoever joins.
- **The chat** decides who comes in (a name that is no name, a key that is in the chat already, a nick that is taken), about names and colors for the whole chat, and gives a user the events meant only for them: the chat knows colors only as ready values: the `/color` command turns the word into a color (`random` picks one), so "this nick is taken" and "color set to blue" are all the chat says; a word that is no color is answered by the program, with the list of colors.
- **The terminal** decides how text looks on one screen, and what a line is.
- **ssh** decides everything about the login and the connection: its rules, its limits, the order libssh reports things in, and the steps of a quit.
- **The program** decides how many connections the server holds (its command line), how many messages a person may send (`FloodGuard`), and when a visit ends and why. It answers the commands that concern only the person: `/help`, a misused or unknown command. It writes the log, on its own thread, as writing to stdout can block.
- **The loop** decides only when: which visit is served in which round. It knows no rules.

## A person joins

1. Alice runs `ssh -T -p 2222 alice@server`. The program's loop is waiting; the new connection wakes it.
2. The firewall has already let Alice's connection through: it allows at most 16 from one address, and from one address 20 new ones at once, then one every 5 seconds ([nftables.md](nftables.md)). The module `ssh` lets her in if it holds fewer than 256 connections (or what the server was started with). Logins in progress count too: a client holds a socket before it has proved anything. The rate is there so that one address can't keep opening logins, nor flood the room with arrivals by reconnecting.
3. The login runs inside `ssh`, over as many rounds as it takes: the key exchange, then authentication with a public key only (passwords are refused), then a session channel and a shell. A pty request is refused, so Alice's terminal stays in line mode and sends whole lines. The login has 60 seconds and at most 20 requests to authenticate, of any kind, as OpenSSH's `MaxAuthTries` counts them, so that a client can't try passwords for the whole minute. `ssh` reports every event of the login to the program, which logs each as a line of its own, with Alice's `ip:port`: each request to authenticate (`AUTH`, with the user name she sent), each request refused after it (`REQUEST`, such as an `exec` or a pty), and, if the login ends without her, how it ended (`LOGIN_FAILED`, or `DROP` for a broken rule). The program reports what happens and leaves scans and floods of attempts to the firewall: a client that is gone before its address can be read is logged as `unknown`.
4. When the login is done, `ssh` hands over Alice's connection. If she typed something before this moment, it has kept it.
5. The program proposes a `Join` command to the log, with her SSH user name, her key and a color it picked for her; today the log applies it at once. The chat alone decides who comes in, and answers with an `Admission`. Its rules, in this order: a name that isn't a nick as it is is refused; a key that is in the chat already is refused, as a person is in the chat once; a nick that is taken, in any case, is refused. Her nick is her name as it is: nothing is removed or cut, so the name the log shows is the nick she gets. `NickPolicy.isAllowed` is the one rule for it: only characters that show, by the rule of `DisplayText` (nothing a terminal could act on, nothing that could fake or reorder a line, nothing invisible, such as a zero-width space, which would make `alice` and `alice` with one of them two nicks that look the same), no byte that wasn't UTF-8, 1 to 24 characters with an emoji counting as one, no space at either end, and no `*` at the start, as it would pass for a server notice. A refused person is told the rule, so that they know what to change. Invisible characters stay in messages, where a zero-width joiner holds an emoji together. Letters that only look alike, such as a Cyrillic а for a Latin one, still get through: that's an open question. A `/nick` later goes through the same rule and the same check of the nick; a refused one leaves the nick as it was and only the person is told.
6. If the chat refuses, the program carries that out and decides nothing: Alice is told why, with exit status 1, and her connection is closed. Either way the log gets one `join` line with what she asked for and what the chat answered (see "The log" below). She never joined, so nobody else hears of it. The lines are "this name is not allowed (only visible characters, at most 24, no space at either end and no * at the start), please connect with another one", "you are already logged in, please try again in a minute" and "name 'alice' is taken, please connect with another one".
7. If the chat admits her, it welcomes her, the room shows her its last 20 messages, as they were said, and tells everyone else "alice joined". The program makes her a visit, with her connection, a new terminal and her user. Her terminal shows the welcome, followed by her prompt with the nick she is known by: `alice: `.

## A message travels

Alice types `hi` and presses Enter. Bob is in the room too.

1. Alice's terminal sends the whole line. Inside the loop's wait, libssh hands the bytes to Alice's connection, which only stores them. Once the wait is over, the server reports them to the loop as an event: Alice sent these bytes.
2. The loop gives the event to Alice's visit, which gives her bytes to her terminal, which makes whole lines out of them. `/width`, `/rlwrap` and the terminal's own answers stop there.
3. The visit asks the `FloodGuard` whether Alice may send one more line: 8 at once, then one a second, counted for her key, so logging in again doesn't start her afresh. Every typed line counts, a command too, as a reply can be much longer than the line that asks for it. Then the program's command list says what the line is: a message, not a command.
4. The visit proposes the message as a `Say` command, the chat applies it, and the room's rule says it's for everyone but Alice, so Bob's user gets a "said" event, which puts him among the users with events. Alice's terminal writes her a new prompt.
5. Still in the same round, after the server's events, the loop serves the users with events. Bob's visit turns the event into text, `alice: hi` in Alice's color, and his terminal puts it above the line Bob may be typing, which moves down with his cursor. The server never sees that line: in line mode Bob's own terminal holds it and echoes his keys. So the terminal doesn't redraw it; it sends codes that open an empty row above the cursor's line, write there, and put the cursor back, whatever the line holds. (With `/rlwrap on`, `rlwrap` holds the line instead and draws it again after a fresh prompt.)
6. Bob's connection only queues the text. Before the loop waits again, the server sends it, as much as Bob's window takes. What doesn't fit waits for the next time.

Alice's input is served before the events on purpose: so whatever she caused reaches the others in the same round.

## A person logs in again

Alice's laptop slept, and she connects again before the server has noticed that her old connection is gone. Or she simply opens a second window. She logs in with the same key, so to the chat she is the same person, who is in the chat once.

1. Her login runs as any other, and the program proposes the `Join`.
2. The chat sees that her key is in the chat already, and refuses: `AlreadyIn`. Her old visit is left as it was, and the others hear nothing.
3. Alice is told "you are already logged in, please try again in a minute" and her new connection is closed. A connection that went silent is noticed in about 90 seconds, and then her user leaves; until then she has to wait.

If Alice quit first and comes back within the moment her old connection takes to close, she has already left the chat: she joins as a new user, and the room hears it as usual. The same holds when her connection was lost and the server has noticed: she left at once, and joins as a new user.

## A person leaves

**While the server runs, a visit ends in one of three ways,** and `Visit.leaveReason` says which: a quit, a drop or a lost connection. Whichever it is, the `VisitRegistry` does the rest in one place: the user leaves the chat as soon as the end is decided, and when the visit is over it writes the closing `leave` line to the log (`quit`, `dropped` with its reason, or `connection lost` with libssh's explanation) and closes the visit.

**Alice quits** with `/quit` or Ctrl-D. `/quit` is a line like any other. Ctrl-D isn't text: it ends her terminal's input, which OpenSSH sends as the end of the channel's input; her connection reports that after any bytes that came before it, and her visit takes it as a quit. Either way her user leaves the chat, and `#main` tells everyone "alice left". Her connection sends what waited for her, then quits the way OpenSSH expects: it tells the client exit status 0, that nothing more comes, and asks it to close. The client closes within a moment; if it doesn't, the connection ends after 2 seconds anyway. Then the program closes her visit.

**Alice's connection is lost**, because her laptop slept or the network went away. When the connection is closed or reset, libssh tells at once, the server reports her connection's end once, and the program serves her visit in the same round, with no timer. Before the program writes to anyone it reads what is waiting on all the sessions, without waiting, because a write would otherwise fail another, innocent session while Alice's end is still unread (see `architecture.md`). When it just goes silent, nothing signals this to the program, so the kernel is asked to: every accepted socket has keepalive on, so a peer that stays silent for 60 seconds gets three checks, 10 seconds apart, and a connection with data that stays unacknowledged for 90 seconds fails; either way a vanished peer fails the socket in about 90 seconds, and the program is expected to notice that the way it does a close (a socket failed by keepalive has not been measured yet; see `architecture.md`). When Alice's connection has ended, the program closes her visit, and her user leaves the chat at once, as after a quit: the room tells everyone "alice left". A connection that died without any sign is therefore noticed after about 90 seconds, and its user leaves then.

**Alice is thrown out** for breaking a rule. She is told why first, where there's something to tell: too many messages, too much input. Her user leaves the chat, which tells everyone "alice left", just as for a quit. The log gets the closing `leave` line with `dropped` and the reason, and her visit is closed without an exit status.

**The server shuts down** on Ctrl-C or SIGTERM. Every person is told "server shutting down", every visit is closed without an exit status, and the log gets its `leave` line with `server shutdown`, or with `quit` for a quit still waiting for the client. Nobody is made to leave the chat, as it ends with the server. What exit code OpenSSH then shows its user isn't pinned down by a test yet.

## The log

Whoever has something to tell calls the `Log` of the module `log` where it happens, and a line is `time level address fingerprint nick event message`, with `-` for what isn't known. `ERROR` is a failure of the server itself, which whoever runs it has to act on; everything that happens to a client is `INFO`, a refusal or a drop too. The lines go through a bounded queue to the log thread, so a stalled stdout can't stop the chat; when the queue is full, the oldest lines go. `ssh` logs the logins and what it can't do, and the program logs what happens in the chat and its own start and stop. The `chat` logs nothing: it answers each command with what it decided, and the program, which knows whose the command was, writes the line. The log thread starts before the server, so that a server that can't start says why.

| When | The event and the message of the line |
|---|---|
| a client asked during its login to authenticate | `auth` and `password refused`, `method refused`, `key offered`, `key refused` or `key accepted`, then `, username 'name'`; the fingerprint column is filled once a key is accepted |
| an authenticated client asked for something else than a session channel and a shell | `request` and `exec refused` or `refused`, then `, username 'name'` |
| a login ended without a client and without a broken rule | `login` and `failed:` with `closed before SSH`, `key exchange failed`, `closed during login` or `login error`, with libssh's explanation, quoted, in parentheses if it gave one |
| a client was thrown out during its login | `login` and `dropped:` with `too many connections`, `login timeout` or `too many auth requests` |
| a person asked to come in, and the chat answered | `join` and `accepted`, with the nick in its column, or `refused, username 'name':` with `nick not allowed`, `already in` or `nick taken` |
| a person asked for another nick | `nick`, with the old nick in its column, and `changed to 'new'`, or `not changed to 'new':` with `nick taken`, `nick not allowed`, `unchanged` or `not in chat`. The chat answers the command with what it decided, and the line is written then |
| a person who was in left the chat | `leave` and `quit`, `dropped, flooding` (or `too much input`, `not reading`), `connection lost` with libssh's explanation, quoted, in parentheses, or `server shutdown` |
| the server starts or stops | `listen` and `listening on :port`; `stop` and `reactor stopped` or `server stopped` |
| an exception nobody caught ends the server | as `ERROR`: `crash` and `unhandled exception`, followed by the exception with its stack trace on lines of their own; the server exits with status 3 |
| `ssh` can't listen or accept | as `ERROR`: `listen` or `accept` and `error:` with libssh's explanation |

Every line about a person who has proved a key carries its fingerprint, and a key is in the chat at most once at a time, so searching the log for it tells what happened to that person. Each connection that reaches the chat leaves one `join` line and, if it was accepted, one `leave` line. Every line about a client carries its `ip:port`, the TCP connection itself, as a firewall or tcpdump sees it; before the key is verified, that is what ties the lines of one login. A client that is gone before the server could read its address is logged as `unknown`. Message contents, passwords and keys are never logged.

**What a client chose stands between quotes** and can't end them: a name or a nick keeps every character that shows (letters of any script, digits, signs, spaces, emoji), and every byte of one that is dangerous or invisible, of what isn't UTF-8, of the quote and of `\` is written as `\xNN`: `'ali\x07ce'`, `'a\xe2\x80\x8bb'` for a zero-width space, `'O\x27Brien'`. libssh's explanation is quoted too, as it can repeat what the client sent. A user name is logged byte for byte as the client sent it: `ssh` hands it over as a `RawUsername`, its bytes, unchecked. The whole line also loses what could start another line or act on a terminal. What shows and what is dangerous is the one rule of `DisplayText`.

```
2026-11-24T09:59:00Z INFO - - - listen listening on :2222
2026-11-24T10:00:00Z INFO 203.0.113.7:50412 - - auth method refused, username 'alice'
2026-11-24T10:00:00Z INFO 203.0.113.7:50412 - - auth key offered, username 'alice'
2026-11-24T10:00:00Z INFO 203.0.113.7:50412 SHA256:abc - auth key accepted, username 'alice'
2026-11-24T10:00:00Z INFO 203.0.113.7:50412 SHA256:abc 'alice' join accepted
2026-11-24T10:05:00Z INFO 203.0.113.7:50412 SHA256:abc 'alice' nick changed to 'carol'
2026-11-24T10:20:00Z INFO 203.0.113.7:50412 SHA256:abc 'carol' leave dropped, flooding
2026-11-24T10:22:00Z INFO 203.0.113.5:40211 - - login dropped: too many connections
2026-11-24T10:25:00Z INFO 198.51.100.4:61002 - - auth password refused, username 'root'
2026-11-24T10:25:01Z INFO 198.51.100.4:61002 - - login failed: closed during login ('Socket error: disconnected')
2026-11-24T10:30:00Z INFO - - - stop server stopped
```

## The three limits

| | Too many messages | Too much input | Not reading |
|---|---|---|---|
| What is counted | lines that would reach the room | bytes received and not yet handled | bytes waiting to be sent |
| The limit | 8 at once, then one a second | 64 KiB | 256 KiB |
| What happens first | that one message isn't sent, and the person is told so; they stay | the person is told and thrown out | the person is thrown out |
| Thrown out | only after 100 refused in a row (`FLOODING`) | at once (`INPUT_OVERFLOW`) | at once (`NOT_READING`) |
| Whose rule | the program's `FloodGuard`, one rule for everyone, counted for each key | the store is `ssh`'s; the visit ends for it, and the program logs it | the store is `ssh`'s; the visit ends for it, and the program logs it |

The "not reading" limit counts only what waits in the server. The client's own window comes first: output goes into it up to the size the client chose (2 MiB for the libssh test client), and a client that never reads is thrown out only after about that much and the 256 KiB more. The window can't be counted too: clients tell the server what they took in only now and then, and a libssh client that reads everything still shows 1.1 MiB as untaken ([progress.md](progress.md)).

A person pasting 20 lines sees 8 of them go out and "too many messages, this one was not sent" for the rest, and stays in. A script that sends 10 MB at once is thrown out for too much input.

## Why one loop

There is one loop for the whole chat, however many rooms there may be.

- **libssh wants one thread.** Every SSH session, and the wait itself, belongs to the loop's thread, so nothing needs a lock. With a loop per room, a person changing rooms would have to move their SSH connection to another thread.
- **Some events cross rooms**, such as a shutdown notice, and with several loops each of them would need queues between threads.
- **One thread has been enough so far.** With 200 users, each writing every 5 seconds on average (the most the message limit lets through), the reactor thread was at 11.5% of one core and 95% of the deliveries took under 20 ms, on loopback. Above that size, and on a real network, it is not measured; see [load-run.md](load-run.md).

Only something that blocks gets a thread of its own: stdout, which the log thread writes to, so that a slow terminal can't stop the chat.
