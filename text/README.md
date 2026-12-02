# text

What is known of text itself, for every module that needs it, behind one class: `Text` is text whether a person's or the program's, with how it is written as bytes, what a character of it is, whether it may be shown, and how to write it out without losing a byte. `Text.Stream` reads text that arrives in pieces. The rest, UTF-8, characters and the rule for what may be shown, is inside, so that one person's input can't act on or fake another's screen, and two names can't look the same. It knows nothing about screens, the chat or SSH.
