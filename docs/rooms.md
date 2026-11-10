# Rooms and private conversations: the target

This is where sshc is going, as agreed: one user per person, rooms that own their rules, and private conversations as rooms of two. None of it is built yet beyond what [how-it-works.md](how-it-works.md) tells; each task that builds a part moves it there, and into [commands.md](commands.md), in the same pull request.

## One user

A person is one user, and the program holds exactly one instance of them, identified by the fingerprint of their key. Their nick, color and everything else are the same wherever they are, and every room refers to that same user, never to a copy.

Logging in again with the same key doesn't make a second user: the new login wins. The old connection is closed with "logged in from elsewhere", and the same user carries on with the new one, keeping their nick, rooms and conversations; nobody else sees them leave or join. This is what a fast reconnect needs, as the server can't tell at once that the old connection is dead. When a user's connection is lost, they leave every room.

## Who does what

The reactor stays one thread and knows no rules. In a round it takes what a user sent and gives it to that user. The user reads it: a message, or a command. A message goes to the user's current room. The room decides, by its rule, who gets it, and puts it in their queues; those users signal, and in the same round the reactor shows and sends it to them.

What concerns only the user doesn't go through a room: replies to `/help` and `/width`, errors, "this nick is taken", setting a color. These go straight back to the user.

Each user has three queues: what came in from their connection, what happened to them in the rooms, and what waits to be sent.

## Rooms

A room knows who is in it and has the rule for who gets what. The basic rule is everyone in the room but the sender. Rooms only announce: someone joined, left, wrote, or changed their nick.

The nick and the color belong to the user, for the whole chat. The chat decides whether a nick is free and a color exists; a change of nick is announced in every room the user is in.

There is one room everyone enters, `#main`, and lines go there until the user moves elsewhere. Other rooms can come later.

## Private conversations

`@bob hi` or `/msg bob hi` opens a room for Alice and Bob, if they don't have one yet, and sends `hi` in it. Alice stays where she is. Bob gets a notice in his stream for every such message, saying only that a message came and from whom; the text isn't shown there. Bob answers the same way. If Bob isn't logged in, Alice is told "bob is not here".

The room is identified by the two keys, so a change of nick doesn't break it.

## Commands

- `/go @bob` moves Alice to the conversation with Bob: her prompt shows it, its messages so far are shown, and her lines go there from now on. `/go #main` moves her back. Moving changes only where her lines go: she stays in every room she's in.
- `/leave @bob` ends the conversation for Alice: she is no longer in it, and gets no notices from it. Bob is told that Alice left it. If she was in it, she is back in `#main`. If Bob writes to her again, the same room opens again, with Alice in it, and she gets a notice as for a first message. When both have left, the room is gone.
- `/delete @bob` removes the room for both at once, and Bob is told that Alice deleted it.
- `/rooms` lists the rooms the user is in.
- `/quit` leaves the whole chat, as now.

## What a line looks like

A line from the user's current room looks as it does now. A line from another room starts with that room's mark: `#main`, or at Alice `@bob` and at Bob `@alice`, the same mark she writes to start a conversation. The prompt always shows the current room.

## Limits

A private room keeps only a bounded number of its last messages. A user can open only a bounded number of private rooms. The message limit covers `/msg` and `@` messages too, so a notice per message can't flood anyone more than messages can.

## Later, not now

Saving conversations, so they outlive both people leaving; and making deletion configurable.

## Order of work

1. **One user:** the pieces that stand for a person today become one user. No behaviour changes.
2. **The user in the chat:** nick and color for the whole chat, replies meant only for the user straight to them, and the new login wins.
3. **Private conversations:** `@` and `/msg`, `/go`, `/leave`, `/delete`, `/rooms`, the room marks and the limits.
