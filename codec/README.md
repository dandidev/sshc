# codec

How records are written as bytes and read back: numbers and length-prefixed byte strings, little-endian.
`ByteWriter` writes, `ByteReader` reads in the same order and raises `DamagedBytes` on what is too short or can't be.
Which fields a record has, and in what order, is its owner's: `club` for commands and snapshots, `raft` for its files
and messages.
