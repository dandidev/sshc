# Classes

## TODAY: the module chat

The module `chat` as the code has it now: every class and interface, with their links. The whole program as it should become is drawn under "TARGET" below; the chat, the terminal and the program's sessions are there already, the deeper `ssh` is not yet.

Arrows: `..|>` implements, `*--` owns (creates it, lives with it), `o--` holds several, `-->` uses (keeps a reference), `..>` creates or calls.

```mermaid
classDiagram
direction LR

class Chat {
    -members
    -room
    +join(fingerprint, username) JoinResult
    +say(member, text)
    +changeNick(member, wanted)
    +changeColor(member, name)
    +leave(member)
}
class JoinResult {
    <<sealed>>
    Joined(member)
    NameRefused
}
class Member {
    fingerprint
    profile
    -events not seen yet
    +takeEvents() List~ChatEvent~
}
class Room {
    -members
    +add(member)
    +remove(member)
    +say(member, text)
    +announce(event)
}
class Profile {
    <<data>>
    nick
    color
}
class NickColor {
    <<enum>>
}
class ChatEvent {
    <<sealed>>
}
class CommandParser {
    +parse(line) Command
}
class Command {
    <<sealed>>
}
class NickPolicy {
    <<object>>
    +cleanNick(raw, fingerprint)
    +shortFingerprint(fingerprint)
}

Chat o-- Member
Chat *-- Room
Chat ..> NickPolicy
Chat ..> JoinResult
Room o-- Member
Member --> Profile
Member ..> ChatEvent
Profile --> NickColor
CommandParser ..> Command
```

## TARGET: the whole structure (proposed names)

This is the target, not today's code. Names come from the design review where they existed, and are proposals until decided.

Four parts, each a Gradle module or the program, so the compiler keeps the borders:
- **ssh**: everything SSH. Lets clients in, counts every connection in one place, and hands over SSH connections. A poll returns both the new connections and the ones that have input, so nobody outside needs callbacks.
- **terminal**: one connection's screen and keyboard, with no idea of chat or SSH: bytes in, finished lines out; text out, put above the typed line (or the rlwrap way), wrapped to the width; `/width` and `/rlwrap` are its own commands.
- **chat**: the pure domain. The chat knows the members by fingerprint, one per key, and the chat-wide name and color rules; a room knows who is in it and who gets what. Everything a member sees is an event, replies to commands included.
- **program**: puts it together and holds the protections. One loop; one session per SSH connection, joining it to a terminal and a member; the flood guard by fingerprint; the admission; the log on its own thread.

### 1. The four parts and where they meet

```mermaid
classDiagram
direction LR

namespace program {
    class EventLoop
    class Sessions
    class ClientSession
    class Admission
    class ServerLog
}
namespace ssh {
    class SshServer {
        <<interface>>
    }
    class SshConnection {
        <<interface>>
    }
    class AdmissionPolicy {
        <<interface>>
    }
    class LoginObserver {
        <<interface>>
    }
}
namespace terminal {
    class Terminal
}
namespace chat {
    class Chat
    class Member
    class CommandParser
}

EventLoop --> SshServer
Sessions --> Chat
ClientSession --> SshConnection
ClientSession *-- Terminal
ClientSession --> Member
ClientSession ..> CommandParser
Admission ..|> AdmissionPolicy
ServerLog ..|> LoginObserver
SshServer --> AdmissionPolicy
SshServer --> LoginObserver
```

### 2. The program

```mermaid
classDiagram
direction LR

class EventLoop {
    one thread
    +run()
    -round() poll then input then events then housekeeping
}
class Sessions {
    -session per member fingerprint
    +open(sshConnection)
    +close(session, reason)
}
class ClientSession {
    -sshConnection
    -terminal
    -member
    -phase
    +processInput()
    +deliver()
    +sendOutput()
    +refresh()
    +close(reason)
}
class ChatView {
    +show(event) StyledText
    +helpText()
}
class FloodGuard {
    -one rule
    -counters by fingerprint
    +check(fingerprint) Verdict
}
class Admission {
    +mayConnect(ip, counts) Boolean
}
class ServerLog {
    own thread, bounded queue
    +connected()
    +dropped()
    +error()
}
class DropReason {
    <<enum>>
}

EventLoop --> Sessions
EventLoop ..> ServerLog
Sessions o-- ClientSession
ClientSession ..> FloodGuard
ClientSession ..> ChatView
ClientSession ..> ServerLog
ServerLog ..> DropReason
```

### 3. ssh

```mermaid
classDiagram
direction LR

class SshServer {
    <<interface>>
    +poll(timeout) PollResult
    +wakeWhenReadable(fd)
    +close()
}
class PollResult {
    newConnections
    connectionsWithInput
}
class SshConnection {
    <<interface>>
    username
    fingerprint
    clientIp
    +read() Received
    +enqueue(bytes)
    +send()
    +overflow
    +hasEnded
    +quit(status)
    +close(status)
}
class AdmissionPolicy {
    <<interface>>
    +mayConnect(ip, counts) Boolean
}
class LoginObserver {
    <<interface>>
    +authenticated(username, fingerprint)
    +loginDropped(ip, reason)
    +error(text)
}
class ConnectionTable {
    the one count of connections by IP
}
class Logins

SshServer ..> PollResult
PollResult ..> SshConnection
SshServer --> AdmissionPolicy
SshServer --> LoginObserver
SshServer *-- ConnectionTable
SshServer *-- Logins
Logins ..> SshConnection : hands over
```

### 4. terminal

```mermaid
classDiagram
direction LR

class Terminal {
    -width
    -rlwrap mode
    +feed(bytes) TerminalInput
    +print(styledLines)
    +prompt(styledText)
}
class TerminalInput {
    lines
    terminal commands handled
    inputEnded
}
class DisplayText {
    what may reach a terminal
}

Terminal ..> TerminalInput
Terminal ..> DisplayText
```

### 5. chat

```mermaid
classDiagram
direction LR

class Chat {
    -members by fingerprint
    -rooms
    +join(fingerprint, username) JoinResult
    +handle(member, command)
    +leave(member)
}
class Member {
    fingerprint
    nick
    color
    -current room
    -events not seen yet
}
class Room {
    -members
    +add(member)
    +remove(member)
    +say(member, text)
}
class CommandParser {
    +parse(line) Command
}
class Command {
    <<sealed>>
}
class NickPolicy {
    allowed name, clean nick, unique in the chat
}
class ChatEvent {
    <<sealed>>
}

Chat o-- Member
Chat *-- Room
Chat *-- NickPolicy
Chat ..> ChatEvent
Room o-- Member
CommandParser ..> Command
```

### The flows

- **Connecting:** `SshServer.poll` accepts, asks `AdmissionPolicy.mayConnect` with the counts of `ConnectionTable`, runs the login, tells `LoginObserver.authenticated` (the `Connect` log line, at the moment it is today), and returns the new connection. `Sessions.open` asks `Chat.join`: a refused name is told and closed with exit status 1; otherwise the member, an existing one for the same key or a new one, gets a `ClientSession`. When the key already has a session, the old one closes ("logged in from elsewhere") and the member stays.
- **Input:** `poll` returns the connections with input. `ClientSession.processInput`: `read()` → `Terminal.feed` (UTF-8, whole lines, `/width` and `/rlwrap` and the terminal's answers handled there) → `CommandParser` → for a message, `FloodGuard.check(fingerprint)` → `Chat.handle`, where the room or the chat rules decide and post events. Nothing is sent while input is handled.
- **Output:** a member with new events signals the loop. `ClientSession.deliver`: `ChatView` turns each event into styled text → `Terminal.print` puts it above the typed line → `SshConnection.enqueue`. Then `sendOutput`, outside the handling of input, sends what the window takes.
- **Leaving:** a quit, a lost connection, flooding, too much input or not reading → `ClientSession.close(reason)` → `Chat.leave(member)` (every room hears it) → `ServerLog.dropped` for a broken rule → `SshConnection.quit` or `close`. A quit's grace period lives inside `ssh`.
- **Housekeeping:** every 500 ms the loop has each session send what had no room and check whether its connection ended. This stays until the signals task.
