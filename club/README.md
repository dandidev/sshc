# club

Users and the room, deterministic and without SSH or terminals: only what needs all users to be decided, as whether a key is in or a nick is free, which under Raft is what the nodes agree on. Whether a name is a nick at all needs no one else, so whoever takes a name in checks it with `Nick.ofOrNull`, and the club is given only nicks and gives back only nicks; whether two nicks are the same name, whatever the letter case, is `Nick.isSameNameAs`. The API is [`ClubApi.kt`](src/nativeMain/kotlin/ClubApi.kt), documented there: the interface `Club`, its factory and the data that crosses. One way in and one way out: `apply` takes a command and returns nothing, and `takeEvents` gives, for each `Presence`, everything that came of it, as a `ClubEvent.Answer` to whoever asked (`Welcome`, `JoinRefused`, `Renamed`, `NickRefused`, `ColorChanged`, `MessageSaid`), one for every command of someone in the club but a leave or `ClubEvent.News` of the room to the others (`Joined`, `Left`, `Said`, `NickChanged`), so that a reader knows by the type which is theirs.

## Commands as bytes

`encodeCommand` and `decodeCommandOrNull` (in `ClubApi.kt`) write a `ClubCommand` as bytes and read it back, for a log that every node applies in the same order. The first byte is the version of the form (2), then the kind, the presence (machine, run, number) and the fields; `NodeRestarted` has the machine and the run instead of a presence, `NodeLost` only the machine; a text is its length and UTF-8 bytes, a color its label. The reader turns down anything damaged: an unknown version or kind, bytes too few or too many, a field over 64 KiB, bytes that aren't UTF-8, a nick that breaks the rule of `Nick` (the reader names the character no nick starts with, as only its user knows it) or a color that isn't written as its label. Whether a command is right (a nick that is free) is not asked there: that is the club's, by the place of the command in the log. A change of the form is a new version.

## A machine that starts again

`ClubCommand.NodeRestarted(node, run)` says that the machine `node` has begun the run `run`: everyone in the club on that machine with another run has lost their connection, and leaves as if they had quit (the others are told `Left`; their nick and key are free). Those of other machines, and of this run, stay. The club doesn't know when to say it: the node that starts does, and the program that runs several nodes sees to that.

## A machine that is gone

`ClubCommand.NodeLost(node)` says that the machine `node` is taken for gone: everyone in the club on it, whatever their run, leaves (the others are told `Left`; their nick and key are free), and each of them is told `ClubEvent.Removed`, the last event for that presence, so that the machine, if it still runs, lets them go too. When to say it is the cluster's: the leader says it of a machine it hasn't heard from for a while.
