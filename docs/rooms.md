# Rooms and private conversations

What sshc's rooms are, and why: one user per person, rooms that own their rules, and private conversations as rooms of two. It was all built and then taken out in 2026-11 (see [design.md](design.md), step 6), to start again from a simpler base; this is what it was, for when rooms come back. The user stories it serves are in [stories.md](stories.md), how it runs is in [how-it-works.md](how-it-works.md), and what a user types is in [commands.md](commands.md).

## One user

A person is one user, and the program holds exactly one instance of them, identified by the fingerprint of their key. Their nick, color and everything else are the same wherever they are, and every room refers to that same user, never to a copy.

Logging in again with the same key doesn't make a second user: the new login wins, keeping their nick, rooms and conversations, starting in the room they were in, and nobody else sees them leave or join. This is what a fast reconnect needs, as the server can't tell at once that the old connection is dead. It is built: [how-it-works.md](how-it-works.md) tells it under "A person logs in again". When a user leaves the chat, whether by `/quit`, a lost connection or a drop, they leave `#main`, and every private room of theirs closes (see "Private conversations"); so every private room has its two people in the chat, and can always be reached by their nicks.

## Who does what

The reactor stays one thread and knows no rules. In a round it takes what a user sent and gives it to that user. The user reads it: a message, or a command. A message goes to the user's current room. The room decides, by its rule, who gets it, and puts it in their queues; those users signal, and in the same round the reactor shows and sends it to them.

What concerns only the user doesn't go through a room: replies to `/help` and `/width`, errors, "this nick is taken", setting a color. These go straight back to the user.

Each user has three queues: what came in from their connection, what happened to them in the rooms, and what waits to be sent.

## Rooms

A room knows who is in it and has the rule for who gets what. The basic rule is everyone in the room but the sender. Rooms only announce: someone joined, left, wrote, or changed their nick.

The nick and the color belong to the user, for the whole chat. The chat decides whether a nick is free and a color exists; a change of nick is announced in every room the user is in.

There is one room everyone enters, `#main`, and lines go there until the user moves elsewhere. Other rooms can come later.

## Private conversations

`@bob hi` or `/msg bob hi` opens a room for Alice and Bob, if they don't have one yet, and sends `hi` in it. Alice goes into the room: she leaves `#main`, and her next lines go to Bob until she moves elsewhere. Bob gets a notice for every such message, wherever he is, saying only that a message came and from whom; the text is shown only in that room itself. Bob answers the same way. If Bob isn't logged in, Alice is told "bob is not here".

The room is identified by the two keys, so a change of nick doesn't break it.

A private room lives while both of its people are in the chat. When one of them leaves the chat, the room closes, the ones they had left included: the other person is told ("alice left the chat, so the conversation is closed"), and is back in `#main` if they were in it. Going to `#main` with `/go #main` doesn't close anything, and neither does `/leave @bob`, which only takes the user out of the room for the other. A new login with the same key keeps the rooms: it takes over a connection the server hasn't noticed is dead, or one that was lost less than 30 seconds ago (`grace-seconds`). After that, or after a quit or a drop, they are gone, and a message opens a new, empty one.

## Commands

- `/go @bob` moves Alice to the conversation with Bob: her prompt shows it, its last messages are shown, and her lines go there from now on. If she had left it, she is a member again; if there is none, she gets "no conversation with bob". Going to a private room takes her out of `#main`, whose members see "alice left"; `/go #main` brings her back ("alice joined") and shows its last messages. She stays a member of her private rooms.
- `/leave @bob` ends the conversation for Alice: she is no longer in it, and gets no notices from it. Bob is told that Alice left it. If she was in it, she is back in `#main`. If Bob writes to her again, the same room opens again, with Alice in it, and she gets a notice as for a first message. When both have left, the room is gone.
- `/delete @bob` removes the room for both at once, and Bob is told that Alice deleted it.
- `/rooms` lists the rooms the user is in.
- `/quit` leaves the whole chat.

## What a line looks like

A line from `#main` looks as it always did: `bob: hi`. A line from a private room starts as the prompt of whoever it is shown to does: `@` and the other person, then the one who said it. On Alice's screen both lines are `@bob alice: szia` and `@bob bob: hello`, on Bob's `@alice alice: szia` and `@alice bob: hello`, so the front of the lines is the same on one screen, whoever speaks. From other rooms only private messages show, as a notice with the room's mark (at Bob `@alice`, the same mark she writes to start a conversation); while the user is in a private room, they aren't a member of `#main`, so it shows nothing. The prompt shows the current room only in a private room, as `@bob alice: `; in `#main`, where everyone starts, it is `alice: `.

## Limits

A room, `#main` too, keeps only a bounded number of its last messages. A user can belong to only a bounded number of private rooms (10): opening a new one, or going back to one left, is refused beyond that, and a room someone else opens isn't. The message limit covers `/msg` and `@` messages too, so a notice per message can't flood anyone more than messages can.

## Later, not now

Saving conversations, so they outlive both people leaving; and making deletion configurable.

## How it was built

1. **One user:** the pieces that stood for a person became one user, with nick and color for the whole chat.
2. **The user in the chat:** the new login wins, and the message limit counts per key.
3. **Private conversations:** `@` and `/msg` open the room of two and bring a notice; `/go @bob` and `/go #main` move between rooms, with the room's last 20 messages (`ROOM_HISTORY_MESSAGES`); `/leave`, `/delete` and `/rooms`; the limit of 10 private rooms per user (`MAX_PRIVATE_ROOMS_PER_USER`); a private room closes when one of its people leaves the chat; and the lines of a private room start with the other person.
