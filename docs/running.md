# Running the server

The server runs in a container on a Raspberry Pi 3 (images, Compose), and the firewall limits each IP address, which the server doesn't.

## The images

`scripts/arm64-images.sh` makes an image of each program for a Raspberry Pi 3 with a 64-bit system (`uname -m` says `aarch64`) and saves it as `build/arm64-images/sshclub-standalone.tar.gz` and `build/arm64-images/sshclub-node.tar.gz`. It needs Docker on the build machine, which makes the arm64 libraries in an emulated container: the first run takes about half an hour, and Docker keeps what it made, so the next ones take minutes. Kotlin/Native compiles for arm64 on the build machine (`./gradlew -Parm64 ...`); the programs are never built on the Pi.

An image holds only the program and the libraries it loads (`FROM scratch`: no shell, no package manager), and runs as a user that is not root.

## On the Pi

```sh
docker load < sshclub-standalone.tar.gz
ssh-keygen -t ed25519 -N '' -f hostkey
sudo chown 65534 hostkey
docker run -d --restart unless-stopped -p 2222:2222 -v "$PWD/hostkey:/hostkey:ro" \
  sshclub-standalone:arm64 2222 /hostkey
```

`ssh-keygen` makes the host key readable by its owner only, so it must belong to the user 65534 the program runs as; a node's `key-file` too.

### With Compose

For a server that anyone may reach, next to other services:

```yaml
services:
  sshc:
    image: sshclub-standalone:arm64
    command: ["2222", "/hostkey"]
    ports:
      - "0.0.0.0:2222:2222"
    volumes:
      - ./hostkey:/hostkey:ro
    networks: [sshc]
    restart: unless-stopped
    logging:
      driver: json-file
      options:
        max-size: "10m"
        max-file: "5"

networks:
  sshc:
```

- Its own network keeps it apart from the containers of the other services; list no other service in it. It can still reach the Internet, and what the Pi itself serves on all its addresses.
- The port is published on IPv4 only: over IPv6 Docker would pass the connections on itself, and the server would see one address for all of them.
- Docker's `json-file` log grows without a limit unless it is given one; `docker compose logs sshc` reads it.
- The server doesn't limit connections per IP address; the firewall does, see below.

#### Firewall

At most 16 open connections from one address, and 20 new ones at once, then one every 5 seconds, as in [the firewall without Docker](#firewall-without-docker). A connection to a published port is forwarded to the container, so the rules go into `DOCKER-USER`, the chain Docker keeps for its user's rules; rules in `INPUT` don't limit it.

```sh
sudo iptables -I DOCKER-USER 1 -p tcp -m conntrack --ctstate NEW -m conntrack --ctstate DNAT --ctorigdstport 2222 \
  -m hashlimit --hashlimit-name sshc --hashlimit-mode srcip --hashlimit-above 12/minute --hashlimit-burst 20 -j DROP
sudo iptables -I DOCKER-USER 2 -p tcp -m conntrack --ctstate NEW -m conntrack --ctstate DNAT --ctorigdstport 2222 \
  -m connlimit --connlimit-above 16 --connlimit-mask 32 -j REJECT --reject-with tcp-reset
sudo iptables -L DOCKER-USER -n -v
```

The same commands with `-D DOCKER-USER` and without the number remove them. They are gone after a restart of the machine unless they are kept the way the machine keeps its other firewall rules.

The arguments after the image name are those of the program (`docs/parameters.md`). A node also needs its two config files and a folder for its Raft log that the user 65534 may write:

```sh
docker run -d --restart on-failure -p 2222:2222 -p 7001:7001 -v "$PWD/hostkey:/hostkey:ro" -v "$PWD/config:/config:ro" \
  -v "$PWD/raft:/data" sshclub-node:arm64 2222 /hostkey --cluster-config /config/cluster.conf --node-config /config/node1.conf
```

with `log-dir=/data/raft1` and `key-file=/config/key` in the node config. A node that is cut off stops with exit status 4, so it needs a restart policy.

## What is where

- `Dockerfile.arm64`: the stage that makes the libraries (`libssh` and `libraft` from their sources at the versions the program was tested with), and the stage that makes an image.
- The `arm64` Gradle property adds the `linuxArm64` target to every module; without it the build is for this machine only, and needs no arm64 library.
- Checked by running the images on an emulated arm64 (SSH login in, a node's start); `sshclub-standalone` also on a real Pi under Compose (a login from the local network). The firewall rules and a node are not tried on a Pi.

## Firewall without Docker

The firewall limits connections per IP address, which the server doesn't: at most 16 open, and 20 new ones at once, then one every 5 seconds.

`/etc/nftables.d/sshc.nft`, for port 2222:

```
table inet sshc {
    set per_ip4 { type ipv4_addr; size 65535; flags dynamic; }
    set per_ip6 { type ipv6_addr; size 65535; flags dynamic; }
    set rate4 { type ipv4_addr; size 65535; flags dynamic; timeout 2m; }
    set rate6 { type ipv6_addr; size 65535; flags dynamic; timeout 2m; }

    chain input {
        type filter hook input priority filter; policy accept;
        iif lo accept
        tcp dport 2222 ct state new add @rate4 { ip saddr limit rate over 12/minute burst 20 packets } drop
        tcp dport 2222 ct state new add @rate6 { ip6 saddr limit rate over 12/minute burst 20 packets } drop
        tcp dport 2222 ct state new add @per_ip4 { ip saddr ct count over 16 } reject with tcp reset
        tcp dport 2222 ct state new add @per_ip6 { ip6 saddr ct count over 16 } reject with tcp reset
    }
}
```

```
sudo nft -c -f /etc/nftables.d/sshc.nft   # check
sudo nft -f /etc/nftables.d/sshc.nft      # load
sudo nft list table inet sshc             # show
sudo nft delete table inet sshc           # remove
```
