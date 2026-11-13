# Design: the parts

The parts the [user stories](stories.md) need, and who owns what, agreed before naming any class. The numbers in brackets are stories. Classes come next, from this; it replaces the target in [classes.md](classes.md) and [how-it-will-work.md](how-it-will-work.md), which get rewritten with the classes.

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
- **Membership:** `/go` to a private room leaves `#main` ("alice left"), `/go #main` joins it again ("alice joined"); private rooms keep their members until `/leave`, `/delete` or quitting. So a user gets nothing from `#main` while in a private room (13), and a notice for every private message wherever they are (10). What isn't for a user never reaches their object, and never their client.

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
Unchanged: one thread that only decides when: wait, serve input, serve events, and every 500 ms check what gives no signal. The `ssh` module stays as it is.

## 7. Limits
- Message limit and flooding: the program (31).
- Each room's history: the room (21).
- Conversations per user: the chat (20).
- Input and output size: the `ssh` module (32, 33).

## 8. Log
Unchanged for now: the program writes `Connect`, `Drop` and errors, on its own thread.

## Open for later
- **The current room on the user:** revisit if more behaviour attaches to it.
- **Waking without the 500 ms check:** find out what libssh offers (a callback when the window opens, a signal for a dead socket).
- **The deeper `ssh`:** a narrower contract for the loop.
- **Archive:** `#main` messages saved daily, compressed, and searchable.
- **Logging:** rethink once the threads are reconsidered.
