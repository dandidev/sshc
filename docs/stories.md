# User stories

What a user does and sees, rooms included, one story a line. The design starts from these: each part it needs must serve a story here. What is built today is told in [how-it-works.md](how-it-works.md); the rooms' target in [rooms.md](rooms.md).

## Joining and talking
1. Alice joins and is welcomed; everyone in `#main` sees "alice joined".
2. Alice types `szia`: everyone in `#main` but her gets it; she gets only a new prompt.
3. Alice types `/nick bob` and the name is taken: only she gets "name 'bob' is taken".
4. Alice types `/nick ali`: every room she is in, private ones too, shows "alice is now ali"; her private rooms stay, as keys identify them.
5. Alice types `/color red`: her nick is red everywhere, and only she gets "color set to red".
6. Alice types `//szia`: `/szia` goes to `#main`.
7. Alice just presses Enter: she gets a new prompt, nothing else happens.
8. Alice sends a line that is too long: the server cuts it at 1024 characters.

## Private conversations
9. Alice types `@bob szia`: their room opens, Bob gets a notice ("alice wrote to you"), and Alice goes into the room: she leaves `#main` (its members see "alice left"), her prompt is `@bob alice: `, and her next lines go to Bob.
10. Bob gets a notice for every private message, wherever he is, without its text; only in that room itself does he see the text, as a line that starts like the prompt of the one it is shown to: `@alice alice: szia` at Bob, `@bob alice: szia` at Alice.
11. Bob types `/go @alice`: he leaves `#main` (its members see "bob left"), his prompt is `@alice bob: `, he gets the conversation's last messages, and his lines go there from now on.
12. Bob types `/go #main`: he joins `#main` again (its members see "bob joined"), his prompt goes back, he gets its last messages, and he stays a member of `@alice`.
13. While Alice is in a private room, she isn't a member of `#main`, so she gets nothing from it.
14. Alice types `@carol szia`, and Carol isn't logged in: only Alice gets "carol is not here".
15. Alice types `/leave @bob`: she is no longer a member, Bob gets "alice left the conversation".
16. After that, Bob writes to Alice, or Alice types `/go @bob`: she is a member again; a message from Bob brings a notice as for a first one.
17. Alice types `/delete @bob`: the room is gone for both, and Bob gets "alice deleted the conversation".
18. Alice types `/go @bob` after it was deleted, or with no such conversation: only she gets "no conversation with bob".
19. Alice types `/rooms`: only she gets the list of her rooms, such as `#main`, `@bob`.
20. Alice opens too many private conversations: only she gets "too many conversations".
21. Alice goes to a room that had more messages than it keeps: she sees only the last ones.

## Commands only for herself
22. Alice types `/help`: only she gets the list of commands, the room commands included.
23. Alice types `/nick` without a name: only she gets "usage: /nick <name>".
24. Alice types `/foo`: only she gets "unknown command /foo, try /help".
25. Alice types `/width 60`: her lines wrap at 60 columns, and only she gets "width set to 60".
26. Alice types `/width` alone: her terminal sends its width, and at the next Enter only she gets "width set to 97".
27. Alice types `/rlwrap on`: her output comes the rlwrap way, and only she gets "rlwrap on".

## Leaving
28. Alice types `/quit` or presses Ctrl-D: she leaves every room, and the others get "alice left".
29. Alice's connection is lost and she doesn't come back within 30 seconds: `#main` shows "alice left", and each private conversation of hers closes: its other person gets "alice left the chat, so the conversation is closed" and, if they were in it, is back in `#main`.
30. Alice logs in from another machine with the same key: the old connection gets "logged in from elsewhere"; her rooms and conversations stay, nobody sees her leave, and she starts in the room she was in.

## Protections
31. Alice sends too many messages: only she gets "too many messages"; if she goes on, she is dropped and her rooms show "alice left".
32. Alice sends too much input at once: only she gets "disconnected: too much input", and her rooms show "alice left".
33. Alice's client doesn't read and its output piles up: the server drops her, and her rooms show "alice left".
34. Alice joins with a name holding control characters: only she gets "this name is not allowed", and her connection closes.
35. The server is full: Alice's connection closes before the login, and only the log gets a `Drop` line.
36. The server shuts down: everyone gets "server shutting down".
