# How sshc works

What the parts are and what happens when a person joins, writes and leaves. A change that makes this untrue fixes it.

## Parts

```
ssh  ──events──▶  program  ──commands──▶  chat
ssh  ◀──calls───  program  ◀──events────  chat
                     │
                  terminal (one per visit)
```

- **ssh** (`SshApi`): connections and logins.
- **chat** (`ChatApi`): users, `#main`, names and colors.
- **terminal**: one person's screen and keyboard.
- **log**: the one log, written from its own thread.
- **program**: joins them. `EventLoop` runs the loop, `VisitRegistry` begins and ends visits, a `Visit` joins a client, a terminal and a user, `FloodGuard` limits messages.

A **client** is the program on the other end; to the program it has a `ClientId`. A **user** is a person in the chat, named by the key's fingerprint. A **visit** joins the two. `ssh` and `chat` don't know each other and never call the program.

## The loop

1. `SshApi.awaitEvents` waits, with no time limit, and returns the SSH events.
2. The program handles them in order; what changes the chat goes through the `CommandLog` to `ChatApi.apply`.
3. `ChatApi.takeEvents` gives what users have to see; their visits write it.
4. The next `awaitEvents` sends the output.

One thread (`reactor`) does all of this, so nothing needs locks. Only the log has a thread of its own, as stdout can block.

## A person joins

1. The firewall lets the connection through ([nftables.md](nftables.md)); `ssh` accepts it below the connection limit (256 by default, logins in progress included).
2. `LoginHandler` runs the login: key exchange, public key only, session channel, shell. A pty is refused, so the client sends whole lines. Limits: 60 s, 20 authentication requests.
3. `ssh` reports `LoggedIn`. The program proposes `Join` with the user name, the key and a random color.
4. The chat answers with an `Admission`. A refused person is told why, and closed with exit status 1.
5. An admitted one gets a visit, the welcome, the last 20 messages and a prompt; the others see the join.

## A message travels

Alice types `hi`. `ssh` reports `Received`; her visit's terminal makes a line of the bytes; the `FloodGuard` allows it; `Say` goes to the chat; the chat has an event for everyone else; each of their visits shows it above the line being typed. Alice gets a new prompt. All in one round.

## A person leaves

A visit ends in one of three ways (`Visit.leaveReason`). The user leaves the chat as soon as that is decided, and `VisitRegistry.closeIfOver` logs the `leave` and closes.

- **Quit** (`/quit`, Ctrl-D): `closeGracefully` sends the exit status and gives the client 2 s to close.
- **Drop**: too many messages, too much input, or not reading. The person is told where possible.
- **Lost**: the socket failed. A silent connection is noticed by TCP keepalive in about 90 s.

A key that has left may join again, even while its old connection still closes. A key still in the chat is refused.

On Ctrl-C or SIGTERM everyone is told "server shutting down" and closed.

## Limits

| | Too many messages | Too much input | Not reading |
|---|---|---|---|
| Counted | typed lines | bytes not yet handled | bytes waiting to be sent |
| Limit | 8 at once, then 1/s per key | 64 KiB | 256 KiB (after the client's window) |
| Result | line refused; dropped after 100 in a row | told and dropped | dropped |

## The log

Each module logs its own part: `ssh` the logins (`auth`, `request`, `login`) and `listen`/`accept` errors; the program `join`, `nick`, `leave`, `stop` and `crash`. The chat logs nothing; it answers commands, and the program writes the line. Every line about a client carries `ip:port`, and the fingerprint once a key is proven. What a client chose is quoted. Messages, passwords and keys are never logged.
