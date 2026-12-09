# link

The way bytes go between the nodes of the club over TCP, proved and sealed with the cluster's key, and the only module that opens sockets to other nodes and sees libsodium. It knows nothing of what the bytes mean: the caller says what to send to which node, and is told what came from which.

## Contract

`LinkApi.kt` is the only public file. A `NodeLink` (made by `NodeLink.startOrNull(self, listenOn, peers, clock, settings, note)`) is driven by the reactor, once per round:

| Call | |
|---|---|
| `queue(node, bytes)` | puts one packet in the queue of `node`; sends nothing |
| `flush()` | dials the nodes that are due, writes what the sockets take of the queues |
| `takeReceived()` | accepts, finishes connections, reads, and returns the packets with their sender |
| `timeUntilDue()` | how long until a connection is to be dialed or a silent one closed |
| `wakeFd` | readable whenever one of the above has something to do |

An address is a `NodeAddress`, made only by `NodeAddress.ofOrNull("127.0.0.1:7001")`: an IPv4 number and a port, never a name, as a lookup could block; the program's cluster file is read with it.

Nothing blocks. `wakeFd` is one epoll descriptor that stands for all the link's sockets; the program gives it to `SshServer.startOrNull` among its `wakeFds`, so the one wait of the reactor, `ssh_event_dopoll`, wakes for the node link too. Reactor thread only.

## How it behaves

- **One connection between two nodes:** the node with the lower number dials the higher. The dialer's first packet holds its number and a random number it draws; the other end refuses anything that is not that, or a node that is not a lower one of the cluster.
- **Proof and sealing:** the other end answers with a random number of its own and a sealed empty packet. Both make a key for each direction from the cluster's key (32 bytes, given to `startOrNull`), both numbers and both node numbers (`crypto_generichash`), and the dialer then sends a sealed empty packet as its proof. Each packet is `crypto_secretbox`-sealed under the count of packets so far that way, so one that is changed, replayed, dropped, moved or taken from another connection is not opened, and the connection is closed. Packets go only when both have proved the key. A greeting that takes over `helloWithin` is given up.
- **A stranger costs nothing:** a connection that was dialed to this node is a stranger until its proof is opened. Before that its first two packets, the greeting and the proof, may hold at most 32 bytes, so that no one without the key can make the node hold more; the old connection of the node it says it is stays until the new one has proved the key, and only then is replaced; and at most `maxStrangers` (32) are open, over which the oldest is closed. The packets after the proof may be 16 MiB.
- **Packets** are a length of four bytes and then the sealed bytes, at most 16 MiB with the 16-byte tag (`MAX_PACKET_BYTES` before sealing). A longer one closes the connection.
- **Queues** are for each node, limited by `maxQueuedBytes`; over it the oldest packets are dropped (Raft stands the loss), never the newest or one half sent. The queue stays when a connection is lost, and the next one sends it all again. A packet may therefore arrive twice, or not at all: what is above must stand both.
- **A lost connection** is dialed again after `reconnectAfter`.
- **Reading** is one chunk of 64 KiB for each ready socket a call, so a flood is spread over rounds.
- **Addresses** are IPv4 numbers; no name is looked up, as that could block.

## What the key does and doesn't give

One key for the cluster: whoever holds it is a node and can claim any node number, and it is read from where the program keeps it, never logged. Only symmetric primitives are used, with 256-bit keys, so there is no public-key exchange for a quantum computer to break. There is no forward secrecy: whoever gets the key later can read traffic that was recorded. A node's number is only known to be a member's; nothing hides how much is sent. A key must be changed on every node at once, by hand.

## Not yet

Hearing that a node is cut off when nothing is sent; a key for each node and forward secrecy; the use of the module by the program, which reads the key.
