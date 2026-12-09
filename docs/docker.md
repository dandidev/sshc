# Images for a Raspberry Pi 3

`scripts/arm64-images.sh` makes an image of each program for a Raspberry Pi 3 with a 64-bit system (`uname -m` says `aarch64`) and saves it as `build/arm64-images/sshclub-standalone.tar.gz` and `build/arm64-images/sshclub-node.tar.gz`. It needs Docker on the build machine, which makes the arm64 libraries in an emulated container: the first run takes about half an hour, and Docker keeps what it made, so the next ones take minutes. Kotlin/Native compiles for arm64 on the build machine (`./gradlew -Parm64 ...`); the programs are never built on the Pi.

An image holds only the program and the libraries it loads (`FROM scratch`: no shell, no package manager), and runs as a user that is not root.

## On the Pi

```sh
docker load < sshclub-standalone.tar.gz
ssh-keygen -t ed25519 -N '' -f hostkey
docker run -d --restart unless-stopped -p 2222:2222 -v "$PWD/hostkey:/hostkey:ro" \
  sshclub-standalone:arm64 2222 /hostkey
```

The arguments after the image name are those of the program (`docs/parameters.md`). A node also needs its two config files and a folder for its Raft log that the user 65534 may write:

```sh
docker run -d --restart on-failure -p 2222:2222 -p 7001:7001 -v "$PWD/hostkey:/hostkey:ro" -v "$PWD/config:/config:ro" \
  -v "$PWD/raft:/data" sshclub-node:arm64 2222 /hostkey --cluster-config /config/cluster.conf --node-config /config/node1.conf
```

with `log-dir=/data/raft1` and `key-file=/config/key` in the node config. A node that is cut off stops with exit status 4, so it needs a restart policy.

## What is where

- `Dockerfile.arm64`: the stage that makes the libraries (`libssh` and `libraft` from their sources at the versions the program was tested with), and the stage that makes an image.
- The `arm64` Gradle property adds the `linuxArm64` target to every module; without it the build is for this machine only, and needs no arm64 library.
- Checked by running the images on an emulated arm64 (SSH login in, a node's start), not yet on a real Pi.
