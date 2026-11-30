# Architecture

## libssh behaviour the design relies on

Measured with libssh 0.12.2.

- A session logging in stays out of the shared `ssh_event`.
- The server sets `O_NONBLOCK` and keepalive on each socket itself.
- After the login, other SSH requests are discarded unanswered.
- `ssh_channel_write` runs libssh's poll, so callbacks only store, and output is sent outside them.
- A write can fail an innocent session while another one's end is unread, so each write polls first.
- That poll can read another client's reopened window, and a send of nothing leaves nothing to end the next wait, so the server then doesn't wait.
- A lost connection gives no callback, so every client is asked after the poll.
- The end of input can be reported before bytes libssh still holds.
- The signal handler is C: a Kotlin one can crash a starting thread.

Not measured: a socket failed by keepalive, and `kill -9` of an OpenSSH client.
