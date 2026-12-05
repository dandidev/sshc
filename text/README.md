# text

What is known of text itself, for every module that needs it, behind one class: `Text` is text whether a person's or the program's, with how it is written as bytes, what a character of it is, whether it may be shown, and how to write it out without losing a byte. `Text.Stream` reads text that arrives in pieces, and `Text.characterEndAt` walks a string character by character without building anything, for busy paths. The rest, UTF-8, characters and the rule for what may be shown, is inside, so that one person's input can't act on or fake another's screen, and two names can't look the same. It knows nothing about screens, the chat or SSH.

How to use it: ask a `Text` what you mean (`isShown`, `length`, `displayable`), but code that runs for every delivery walks the string with `Text.characterEndAt` and makes no `Text` or list on the way.
