# How sshc works

```
ssh  ──events──▶  program  ──commands──▶  chat
ssh  ◀──calls───  program  ◀──events────  chat
                     │
                  screen (one per visit) ──▶ terminal
```

- One thread (`reactor`) runs the loop: wait for SSH events, handle them, show the chat's events. The log has its own thread.
- `ssh` lets in only logged-in clients (public key, no pty). The chat decides who joins. The program joins a client, a screen and a user into a visit.
- A visit ends by a quit, a drop (flooding, too much input, not reading) or a lost connection; the user leaves the chat as soon as that is decided.
- Messages, passwords and keys are never logged.
