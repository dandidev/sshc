#!/usr/bin/env bash
# Makes the images of both programs for a Raspberry Pi 3 (arm64) and saves them as build/arm64-images/<program>.tar.gz,
# to be loaded there with `docker load < <program>.tar.gz`. The libraries come from Dockerfile.arm64 (slow the first
# time), the programs from Gradle's cross-compilation, the images from Dockerfile.arm64 again.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

OUT=build/arm64-images
CONTEXT=build/arm64-bin
PROGRAMS=(sshclub-standalone sshclub-node)

mkdir -p "$CONTEXT" "$OUT"

echo "==> the arm64 libraries"
docker build --platform linux/arm64 -f Dockerfile.arm64 --target sysroot-files --output build/arm64-sysroot "$CONTEXT"

echo "==> the arm64 programs"
./gradlew --console=plain -q -Parm64 linkStandaloneReleaseExecutableArm linkNodeReleaseExecutableArm
cp build/bin/arm/standaloneReleaseExecutable/sshclub-standalone.kexe build/bin/arm/nodeReleaseExecutable/sshclub-node.kexe "$CONTEXT/"

for program in "${PROGRAMS[@]}"; do
  echo "==> the image of $program"
  docker build --platform linux/arm64 -f Dockerfile.arm64 --build-arg PROGRAM="$program" -t "$program:arm64" "$CONTEXT"
  docker save "$program:arm64" | gzip >"$OUT/$program.tar.gz"
done
ls -lh "$OUT"/*.tar.gz
