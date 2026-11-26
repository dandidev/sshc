# Chat commands

Join with `ssh -T -p <port> <name>@<host>`, with a public key; the user name is your nick. With line editing: `rlwrap -A ssh -T ...`, then `/rlwrap on`.

| Command | Does |
|---|---|
| `/help` | lists the commands |
| `/nick <name>` | changes your nick |
| `/color <name>` | changes your color, or `random` |
| `/width [columns]` | wraps at that width; alone, asks your terminal, then press Enter |
| `/rlwrap on\|off` | on only if you joined with `rlwrap` |
| `/quit` | leaves, as Ctrl-D does |

`//text` sends a message starting with `/`. Every typed line counts toward the limit: 8 at once, then one a second.
