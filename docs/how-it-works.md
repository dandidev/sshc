# How sshc works

```
ssh  ──events──▶  program  ──commands──▶  club
ssh  ◀──calls───  program  ◀──events────  club
                     │
                  screen (one per visit) ──▶ terminal
```

- One thread (`reactor`) runs the loop: wait for SSH events, handle them, show the club's events. The log has its own thread.
- `ssh` lets in only logged-in clients (public key, no pty). The club decides who joins; if it doesn't answer at once, the person waits and is told, and is turned away after 10 s. A typed line it does not answer at once is reported as waiting; after 10 s without an answer everyone on the node is dropped. The program joins a client, a screen and a user into a visit.
- A visit ends by a quit, a drop (flooding, too much input, not reading, no answer from the club) or a lost connection; the user leaves the club as soon as that is decided.
- Started alone, the club is in memory and applies a command at once. Started with `--cluster <file>`, the program is one node of a cluster (`cluster` package): the club is the `ReplicatedClub`, and the event loop, after the SSH events of a round, has the `Cluster` do what is due (read the link, let Raft decide, write the log, send, apply) before the house hands out what the club said. A command typed on one node goes to the leader, is on a majority's disks, and is then applied on every node, so a message typed on one node reaches the users of all. The node's first command, once a leader is known, says that its earlier runs are gone: whoever was on them leaves. A join or a line that waits for the majority is told and given up as it is alone. The leader hears every node at each heartbeat (50 ms unless the cluster file says otherwise); a node it hasn't heard from for 10 s (the `silence`) is given to the log as lost (`NodeLost`), so its users leave on every node and their nicks and keys are free; if the node still runs, it applies the same entry when it hears the cluster again, tells its users "lost contact with the club" and closes their connections. A node that has known of no leader for 10 s (cut off, or a leader without a majority) tells its users the same, closes them and stops with exit status 4; whatever runs it (Docker, with a restart policy) starts it again, and its restart removes its users everywhere.
- Messages, passwords and keys are never logged.
