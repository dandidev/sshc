# Chat commands

## Joining

```
ssh -T -p <port> <name>@<host>
rlwrap -A ssh -T -p <port> <name>@<host>    # then type /rlwrap on
```

- Public key only (`ssh-keygen -t ed25519`). Without `-T`, `ssh` warns that the pty was refused.
- The user name is your nick; your color is random.
- Your key is you: a second login while you are in is refused. A silent connection is noticed in about 90 s.
- You get the welcome, the last 20 messages and your prompt.

## Lines

Text goes to everyone else in `#main`. `//text` sends a message starting with `/`. Spaces at the ends and control characters are removed, an empty line sends nothing, and a line is cut at 1024 characters.

## Commands

| Command | Does |
|---|---|
| `/help` | lists the commands |
| `/nick <name>` | changes your nick; everyone sees it with 8 characters of your fingerprint |
| `/color <name>` | `red`, `green`, `yellow`, `blue`, `magenta`, `cyan`, `orange`, `pink` or `random` |
| `/width [columns]` | wraps messages at 1–10 000 columns (80 at first); alone, it asks your terminal: press Enter to send the answer |
| `/rlwrap on\|off` | turn it on only if you joined with `rlwrap`; otherwise your typed line is hidden |
| `/quit` | leaves; so does Ctrl-D on an empty line |

- **A nick** has only visible characters, at most 24, no space at either end, no `*` at the start, and is free in any case. It is taken as it is or refused.
- `/width` and `/rlwrap` last for one connection. Run `/width` again after resizing. Wide characters count as one column.
- Ctrl-R shows your typed line again after a message split it.

## Message limit

Every typed line counts: 8 at once, then one a second, per key. A line over it is not sent; after 100 refused in a row you are disconnected.
