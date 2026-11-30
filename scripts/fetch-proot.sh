#!/usr/bin/env bash
# Grabs Termux's aarch64 proot build (+ libtalloc) and drops it into jniLibs, renamed so
# Android extracts it as an executable into the app's nativeLibraryDir.
#
# Needs: curl, ar (binutils), tar, xz, patchelf, readelf
set -euo pipefail

REPO=https://packages.termux.dev/apt/termux-main
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/runedroid/src/main/jniLibs/arm64-v8a
PREFIX=data/data/com.termux/files/usr
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

echo ">> Fetching Termux package index"
curl -fsSL "$REPO/dists/stable/main/binary-aarch64/Packages" -o "$work/Packages"

deb_path() {
  awk -v p="$1" '$1=="Package:"{cur=$2} cur==p && $1=="Filename:"{print $2; exit}' "$work/Packages"
}

for pkg in proot libtalloc libandroid-shmem; do
  f=$(deb_path "$pkg")
  [ -n "$f" ] || { echo "!! $pkg not found in Termux index"; exit 1; }
  echo ">> $pkg: $f"
  curl -fsSL "$REPO/$f" -o "$work/$pkg.deb"
  mkdir -p "$work/$pkg"
  (cd "$work/$pkg" && ar x "../$pkg.deb" && tar xf data.tar.*)
done

mkdir -p "$OUT"
cp "$work/proot/$PREFIX/bin/proot" "$OUT/libproot.so"
cp "$work/proot/$PREFIX/libexec/proot/loader" "$OUT/libproot-loader.so"
cp -L "$work/libtalloc/$PREFIX/lib/libtalloc.so.2" "$OUT/libtalloc.so"
cp -L "$work/libandroid-shmem/$PREFIX/lib/libandroid-shmem.so" "$OUT/libandroid-shmem.so"

# Termux binaries look for /data/data/com.termux/...; point them at our own lib names.
patchelf --remove-rpath "$OUT/libproot.so"
patchelf --replace-needed libtalloc.so.2 libtalloc.so "$OUT/libproot.so"
patchelf --set-soname libtalloc.so "$OUT/libtalloc.so"
patchelf --remove-rpath "$OUT/libtalloc.so" || true
patchelf --remove-rpath "$OUT/libandroid-shmem.so" || true
chmod 755 "$OUT"/*.so

echo ">> Dynamic deps:"
bad=0
for f in libproot.so libtalloc.so libandroid-shmem.so; do
  for n in $(readelf -d "$OUT/$f" | awk '/NEEDED/{gsub(/[\[\]]/,"",$5); print $5}'); do
    case "$n" in
      libc.so|libdl.so|libm.so|liblog.so|libtalloc.so|libandroid-shmem.so) echo "   $f -> $n" ;;
      *) echo "!! $f needs $n which Android doesn't provide"; bad=1 ;;
    esac
  done
done
[ $bad = 0 ] || exit 1
echo ">> proot ready in $OUT"
