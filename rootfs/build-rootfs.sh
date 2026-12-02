#!/usr/bin/env bash
# Builds the Linux environment the app downloads: Debian trixie arm64 + OpenJDK 21 +
# Mesa (Turnip for Adreno over KGSL, Zink for OpenGL) + RuneLite launcher.
#
# usage: rootfs/build-rootfs.sh [output.tar.xz]
#   MESA_VERSION=26.0.1 rootfs/build-rootfs.sh   # pin Mesa instead of "latest"
#
# On an x86 PC you need arm64 emulation for docker first:
#   docker run --privileged --rm tonistiigi/binfmt --install arm64
# (much slower than the GitHub arm64 runner – CI is the easy way)
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "${1:-rootfs-arm64.tar.xz}")
name=runedroid-rootfs-$$
stage=$(mktemp -d)
SUDO=$([ "$(id -u)" = 0 ] && echo "" || echo sudo)

cleanup() { docker rm -f "$name" >/dev/null 2>&1 || true; $SUDO rm -rf "$stage"; }
trap cleanup EXIT

docker run --platform linux/arm64 --name "$name" \
  -e MESA_VERSION="${MESA_VERSION:-latest}" \
  -v "$here":/build:ro \
  debian:trixie bash /build/inside.sh

echo ">> Exporting filesystem"
docker export "$name" | $SUDO tar -x -C "$stage" --numeric-owner --exclude='dev/*'
$SUDO rm -f "$stage/.dockerenv"
$SUDO rm -rf "$stage/proc/"* "$stage/sys/"* "$stage/tmp/"*

# Docker bind-mounts these during the build; write real ones for proot.
printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' | $SUDO tee "$stage/etc/resolv.conf" >/dev/null
printf '127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n' | $SUDO tee "$stage/etc/hosts" >/dev/null
echo runedroid | $SUDO tee "$stage/etc/hostname" >/dev/null

# Two copies: .tar.zst (unpacks several times faster on the phone; used by current app versions)
# and .tar.xz (what older app versions download).
command -v zstd >/dev/null || { $SUDO apt-get update -qq && $SUDO apt-get install -y -qq zstd; }
tarball=$(mktemp)
$SUDO tar -C "$stage" --numeric-owner -cf - . > "$tarball"
echo ">> Compressing to $out"
xz -T0 -6 < "$tarball" > "$out"
zst="${out%.tar.xz}.tar.zst"
echo ">> Compressing to $zst"
zstd -q -T0 -19 -f "$tarball" -o "$zst"
rm -f "$tarball"
ls -lh "$out" "$zst"
