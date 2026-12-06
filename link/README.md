# link

The way bytes go between the nodes of the club over TCP, and the only module that opens sockets to other nodes. It knows nothing of what the bytes mean: the caller says what to send to which node, and is told what came from which.

## Contract

`LinkApi.kt` is the only public file. A `NodeLink` (made by `NodeLink.startOrNull(self, listenOn, peers, clock, settings, note)`) is driven by the reactor, once per round:

| Call | |
|---|---|
| `queue(node, bytes)` | puts one packet in the queue of `node`; sends nothing |
| `flush()` | dials the nodes that are due, writes what the sockets take of the queues |
| `takeReceived()` | accepts, finishes connections, reads, and returns the packets with their sender |
| `timeUntilDue()` | how long until a connection is to be dialed or a silent one closed |
| `wakeFd` | readable whenever one of the above has something to do |

Nothing blocks. `wakeFd` is one epoll descriptor that stands for all the link's sockets; the program gives it to `SshServer.startOrNull` among its `wakeFds`, so the one wait of the reactor, `ssh_event_dopoll`, wakes for the node link too. Reactor thread only.

## How it behaves

- **One connection between two nodes:** the node with the lower number dials the higher. The dialer sends its own number as the first packet; the other end refuses a first packet that is not the number of a lower node of the cluster, or does not come within `helloWithin`.
- **Packets** are a length of four bytes and then the bytes, at most 16 MiB. A longer one closes the connection.
- **Queues** are for each node, limited by `maxQueuedBytes`; over it the oldest packets are dropped (Raft stands the loss), never the newest or one half sent. The queue stays when a connection is lost, and the next one sends it all again. A packet may therefore arrive twice, or not at all: what is above must stand both.
- **A lost connection** is dialed again after `reconnectAfter`.
- **Reading** is one chunk of 64 KiB for each ready socket a call, so a flood is spread over rounds.
- **Addresses** are IPv4 numbers; no name is looked up, as that could block.

## Not secure yet

Nothing here proves who a node is: its number is only a claim, and nothing is encrypted. Until that is built, the port must be reachable only by the nodes (a firewall, or a private address as `listenOn`).

## Not yet

Hearing that a node is cut off when nothing is sent; authentication and encryption; the use of the module by the program.
