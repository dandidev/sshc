# Chat commands

What a user can type in the chat, and what the server answers. The limits and their values are in [parameters.md](parameters.md).

## Joining

```
ssh -T -p <port> <name>@<host>
```

- **Login:** only with a public key. Create one with `ssh-keygen -t ed25519` if you have none.
- **`-T`:** keeps `ssh` from asking for a pty. The server refuses one anyway, and without `-T` `ssh` prints `PTY allocation request failed`.
- **Your nick:** the SSH username. If someone in the room already has it, you are refused: `* name 'alice' is taken, please connect with another one`, and the connection closes. Connect with another name.
- **Your color:** random at first.
- **What you see first:** the welcome, then the last 20 messages of the room, as they were said, then your prompt.
- **Logging in again:** your key is you. When your connection is lost, you leave the chat at once and the others see it. A new login with the same key while the old connection is still open is refused: `* you are already logged in, please try again in a minute`, and the old connection carries on. A connection that went silent is noticed in about 90 seconds; then you can log in again. `/width` and `/rlwrap` belong to one connection, so set them again.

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

**Where your lines go:** to `#main`, the one room.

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
| Someone else has it, in any case | `* name 'bob' is taken`, as at login |
| Not a nick as it is | `* this name is not allowed (only visible characters, at most 24, no space at either end and no * at the start)`; your nick stays |
| Same as now | Nothing |

- **The name is taken as it is or refused,** by the same rule as at login: nothing is removed or cut. Only characters that show are allowed, so that two nicks can't look the same; at most 24 of them, an emoji counting as one; no space at either end, and no `*` at the start, so a nick can't look like a server notice.

### `/color <name>`
Changes the color of your nick: `red`, `green`, `yellow`, `blue`, `magenta`, `cyan`, `orange`, `pink`, or `random`. Upper or lower case doesn't matter.

| Case | Answer |
|---|---|
| A known color | `* color set to blue` |
| `random` | A color is picked, and the answer says which: `* color set to blue` |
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

**What counts:** every line you type, a command, a misused or unknown one included. A reply can be much longer than the line that asks for it, so no line is free.

**How much:** up to 8 at once, then one more each second. The limit belongs to your key, so logging in again doesn't reset it.

**Over the limit:** you get `* too many messages, this one was not sent`, and the message is lost. After 100 refused in a row, the server ends the connection with `* disconnected: too many messages`.
