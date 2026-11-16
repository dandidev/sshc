# Chat commands

What a user can type in the chat, and what the server answers. The limits and their values are in [parameters.md](parameters.md).

## Joining

```
ssh -T -p <port> <name>@<host>
```

- **Login:** only with a public key. Create one with `ssh-keygen -t ed25519` if you have none.
- **`-T`:** keeps `ssh` from asking for a pty. The server refuses one anyway, and without `-T` `ssh` prints `PTY allocation request failed`.
- **Your nick:** the SSH username. If someone in the room already has it, you get the first free one with a suffix, such as `alice-2`.
- **Your color:** random at first.
- **Logging in again:** your key is you. A new login with the same key, from another window or after your connection dropped, takes over (a lost connection keeps you in the chat for 30 seconds, so that you can come back to your nick, your rooms and what you missed; after that you leave, and your private rooms close): the old one gets `* logged in from elsewhere` and is closed, and you carry on with your nick and color, without the others seeing you leave or join. `/width` and `/rlwrap` belong to one connection, so set them again.

Your own terminal edits the line, and sends it as a whole when you press Enter. A message that arrives while you type goes above your line, which moves down unchanged.

**With `rlwrap`**, the line you type is kept whole even when it is longer than a row, and you get arrow keys and history:
```
rlwrap -A ssh -T -p <port> <name>@<host>
```
Then type `/rlwrap on` once you are in: see [`/rlwrap`](#rlwrap-onoff). `rlwrap` has to be installed, for example with `sudo pacman -S rlwrap` or `sudo apt install rlwrap`.

## Lines and commands

| You type | What happens |
|---|---|
| `text` | A message to everyone else in the room. Your own terminal already shows it, so the server doesn't send it back. |
| `/command ...` | A command: it never reaches the others, even if mistyped. |
| `//text` | A message that starts with a slash: `//etc/passwd` sends `/etc/passwd`. |
| `@nick text` | A private message to one person, the same as [`/msg nick text`](#msg-nick-text). |

**How many private rooms:** at most 10 at a time. At the limit you can't open another, nor go back to one you left: you get `* too many conversations, leave or delete one first`. A room someone else opens with you isn't refused.

**Where your lines go:** to `#main`, until you [`/go`](#go-main-nick) to a private room or write to someone with `@nick`; then to that room, until you go back.

- **What a line keeps:** spaces at the start and the end are removed. An empty line sends nothing. Control characters and terminal codes are removed.
- **Long lines:** a line is cut at 1024 characters, without notice.

## Commands

### `/help`
Lists the commands, from the program's one list of them, `UserCommand`.

### `/nick <name>`
Changes your nick. Everyone in the room sees `* oldname (abcd1234) is now newname`, with the first 8 characters of your key's fingerprint, so a new name can still be traced to the same key.

| Case | Answer |
|---|---|
| No name | `* usage: /nick <name>` |
| Someone else has it, in any case | `* name 'bob' is taken`. Unlike at login, no suffix is added. |
| Same as now | Nothing |

- **Cleaning the name:** control characters are removed, as are a leading `*` and spaces, so a nick can't look like a server notice. A name longer than 24 characters is cut.
- **Nothing left after cleaning:** you become `guest-` followed by the start of your fingerprint.

### `/color <name>`
Changes the color of your nick: `red`, `green`, `yellow`, `blue`, `magenta`, `cyan`, `orange`, `pink`, or `random`. Upper or lower case doesn't matter.

| Case | Answer |
|---|---|
| A known color | `* color set to blue` |
| An unknown one | `* unknown color — try: red, green, …` |
| No name | `* usage: /color <name>` |

### `/width [columns]`
Sets how wide your screen is, so that a long message is wrapped to it. Without wrapping, the terminal wraps it for you, and the second row is written over the line you are typing. Until you set a width, it is 80 columns.

**With a number**, from 1 to 10 000:
```
you: /width 120
* width set to 120
```
Anything else, such as `0`, `abc` or `20000`, gets `* usage: /width [columns]`.

**Without a number**, the server asks your terminal:

1. **You:** type `/width`. The server answers `* press Enter to send your terminal size`, and asks your terminal for its size.
2. **Your terminal:** answers right away, as if you typed it, so the answer shows up in your line, for example `^[[40;120R`.
3. **You:** press Enter. The server takes the size from the answer, doesn't pass it on, and replies `* width set to 120`.

You have to press Enter yourself: the server can only write to your screen, not into what you type.

- **Text after the answer:** if you typed some, it is handled as a normal line.
- **No answer by the next Enter:** you get `* your terminal didn't send its size, try /width <columns>`, and the line is handled as usual.
- **An answer outside 1 – 10 000:** it is brought within the limits.

**Limits:**
- **Resizing:** after you resize your window, run `/width` again. The server can't see the change.
- **Wide characters:** every character counts as one column. A message with Chinese, Japanese or Korean text, or with many emoji, is wider than counted, and may still run over your line.
- **Your own text:** the width doesn't help when the line you type is longer than one row. A message then splits it, and Ctrl-R shows it again on a new line.
- **This connection only:** after you reconnect, the width is 80 again.

### `/rlwrap on|off`
Tells the server whether you joined with `rlwrap`, so that messages arriving while you type show up right. Turn it on only if you did: the server can't see which client you run. **This connection only:** after you reconnect it is off again.

| Mode | How it shows a message | Use it with |
|---|---|---|
| `off` (the default) | Puts it above the line you are typing, which moves down unchanged. The server can't redraw your line: your terminal holds it. | a plain `ssh -T` |
| `on` | Clears your line, writes the message, then a new prompt. `rlwrap` then draws your line again after the prompt, however long it is. | `rlwrap -A ssh -T ...` |

| Case | Answer |
|---|---|
| `on` or `off`, in any case | `* rlwrap on` or `* rlwrap off` |
| Anything else | `* usage: /rlwrap on|off` |

**Wrong mode for your client:**
- **`on` without `rlwrap`:** brings back the old fault. The line you type vanishes from the screen, but your terminal still has it: Backspace then eats the prompt, and Enter still sends the whole line.
- **`off` with `rlwrap`:** a message shows up twice, and the prompt is lost.

**`/width` in this mode:** with rlwrap on, the terminal wraps long messages itself, so the width doesn't matter. It is kept, and counts again once rlwrap is off.

### `/msg <nick> <text>`
Writes to one person only, in your private room of two, which the first message opens; `@bob szia` does the same. You go into the room: you leave `#main` (its members see `* alice (abcd1234) left`), you get `* you are in @bob`, the room's last lines, and the prompt `@bob alice: `, and your next lines go to Bob until you `/go` elsewhere. If Bob is in the room, he sees your line as a message that starts like his prompt, with you in front: `@alice alice: szia`; wherever else he is, he gets `* @alice wrote to you`, without the text, which he reads when he goes to the room with `/go`. Nobody else hears of it. The room is named by your two keys, so a new nick doesn't break it.

| Case | Answer |
|---|---|
| Nobody called `bob` is logged in, in any case | `* bob is not here` |
| Your own nick | `* you can't write to yourself` |
| No nick or no text | `* usage: /msg <nick> <text>` |

When you leave the chat, your private rooms close: the other person in each gets `* alice left the chat, so the conversation is closed`, and is back in `#main` if they were in it. A new message opens a new, empty room.

### `/go #main|@<nick>`
Moves you to `#main`, or to your private room with the person called `nick` (`/go bob` works too).

- **To a private room:** you leave `#main`, whose members see `* alice (abcd1234) left`. You get `* you are in @bob` and the room's last 20 messages, and your prompt shows the room: `@bob alice: `. Every line from the room, the history too, starts with the other person, so on your screen all of them start with `@bob`: `@bob alice: szia` is yours, `@bob bob: hello` is Bob's. Your lines go there from now on. You stay a member of the room when you leave it.
- **Back to `#main`:** its members see `* alice (abcd1234) joined`. You get `* you are in #main` and its last 20 messages, and the prompt is `alice: ` again.
- **In a private room** you get nothing from `#main`, but a notice for a private message from anyone else.
- **Counts as a message** for the [message limit](#the-message-limit), as others see what it does.

| Case | Answer |
|---|---|
| No conversation with that person yet | `* no conversation with bob` |
| Nobody called `bob` is logged in | `* bob is not here` |
| Your own nick | `* you can't write to yourself` |
| Another room name such as `#lobby`, or no name | `* usage: /go #main|@<nick>` |
| The room you are in | Nothing |

### `/leave @<nick>`
Leaves your private room with the person called `nick` (`/leave bob` works too). The room stays for the other: if they belong to it, they get `* alice left the conversation`. You get `* you left the conversation with bob`. If you were in the room, you are back in `#main`: its members see `* alice (abcd1234) joined`, and you get `* you are in #main` and its last 20 messages. Once both have left, the room is gone.

If the other writes to you again, the room opens again with you in it, and you get `* @bob wrote to you` as for a first message; `/go @bob` takes you back in too.

| Case | Answer |
|---|---|
| You already left it, or there is none | `* no conversation with bob` |
| Nobody called `bob` is logged in | `* bob is not here` |
| Your own nick | `* you can't write to yourself` |
| `#main`, another room name, or no name | `* usage: /leave @<nick>` |

**Counts as a message** for the [message limit](#the-message-limit), as the other sees what it does.

### `/delete @<nick>`
Deletes your private room with the person called `nick` for both of you, with its messages. You get `* you deleted the conversation with bob`, and the other, if they belong to it, `* alice deleted the conversation`. Whoever was in the room is back in `#main`, as with `/leave`. You can delete a room you have left; a later message from either of you opens a new, empty one. The answers to a wrong nick are those of `/leave`, and it **counts as a message** too.

### `/rooms`
Lists the rooms you belong to: `* rooms: #main (here), @bob, @carol`. The room you are in is marked `(here)`. Only you see it, and it doesn't count as a message.

### `/quit`
Leaves the room. The others see `* yourname (abcd1234) left`. Ctrl-D on an empty line (end of input) does the same, and Ctrl-C ends `ssh` itself.

## Keys

| Key | What it does |
|---|---|
| Enter | Sends the line. |
| Backspace | Erases in the line you are typing. Your terminal does this, not the server. |
| Ctrl-R | Shows the line you are typing again, on a new line. Useful after a message split it. With `rlwrap`, it searches your history instead. |
| Ctrl-U | Erases the whole line you are typing. |
| Ctrl-D | On an empty line: leaves, like `/quit`. In a line you are typing, it sends what you have typed so far, without Enter, so it doesn't count as a line yet. |
| Ctrl-C | Ends `ssh`. |

## The message limit

**What counts:** messages, private ones too, `/go`, `/leave`, `/delete`, `/nick` and `/color`, because they reach the others. `/help`, `/width`, `/rlwrap` and `/quit` concern only you, so they don't count.

**How much:** up to 8 at once, then one more each second. The limit belongs to your key, so logging in again doesn't reset it.

**Over the limit:** you get `* too many messages, this one was not sent`, and the message is lost. After 100 refused in a row, the server ends the connection with `* disconnected: too many messages`.
