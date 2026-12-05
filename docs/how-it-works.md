# How sshc works

```
ssh  ──events──▶  program  ──commands──▶  club
ssh  ◀──calls───  program  ◀──events────  club
                     │
                  screen (one per visit) ──▶ terminal
```

- One thread (`reactor`) runs the loop: wait for SSH events, handle them, show the club's events. The log has its own thread.
- `ssh` lets in only logged-in clients (public key, no pty). The club decides who joins; if it doesn't answer at once, the person waits and is told, and is turned away after 10 s. The program joins a client, a screen and a user into a visit.
- A visit ends by a quit, a drop (flooding, too much input, not reading) or a lost connection; the user leaves the club as soon as that is decided.
- Messages, passwords and keys are never logged.
