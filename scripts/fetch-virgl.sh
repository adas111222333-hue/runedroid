#!/usr/bin/env bash
# The GPU server for phones without an Adreno GPU (Mali, Xclipse, PowerVR…): Termux's build of
# virglrenderer (with Venus), which runs on the Android side and uses the phone's own Vulkan
# driver. The game's Mesa inside the Linux environment (Venus + Zink) talks to it over a socket,
# because Android's GPU drivers can't be loaded into the environment's glibc programs directly.
#
# Copies virgl_test_server, virgl_render_server and every library they need (except Android's
# own) into jniLibs, renamed lib*.so so Android extracts them into nativeLibraryDir:
#   libvirgl_test_server.so, libvirgl_render_server.so, librdv_<name>.so
#
# Needs: curl, ar (binutils), tar, xz, zstd, patchelf, readelf
set -euo pipefail

REPO=https://packages.termux.dev/apt/termux-main
ROOT=$(cd "$(dirname "$0")/.." && pwd)
DEST=$ROOT/runedroid/src/main/jniLibs/arm64-v8a
PREFIX=data/data/com.termux/files/usr
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# Libraries Android itself provides to apps (the GPU driver comes in through libvulkan.so).
ANDROID_LIBS=" libc.so libdl.so libm.so liblog.so libz.so libandroid.so libvulkan.so libEGL.so \
libGLESv1_CM.so libGLESv2.so libGLESv3.so libnativewindow.so libmediandk.so libjnigraphics.so libsync.so "

echo ">> Fetching Termux package index"
curl -fsSL "$REPO/dists/stable/main/binary-aarch64/Packages" -o "$work/Packages"

field() { # package, field name
  awk -v p="$1" -v f="$2:" '$1=="Package:"{cur=$2} cur==p && $1==f{sub(/^[^:]+: */,""); print; exit}' "$work/Packages"
}

# The package and everything it depends on (Termux works its dependencies out from the ELF files).
declare -A seen=()
queue=(virglrenderer-bin)
while [ ${#queue[@]} -gt 0 ]; do
  pkg=${queue[0]}; queue=("${queue[@]:1}")
  [ -n "${seen[$pkg]:-}" ] && continue
  seen[$pkg]=1
  f=$(field "$pkg" Filename)
  if [ -z "$f" ]; then
    # A virtual package (like vulkan-loader): what it stands for is Android's own, or unneeded.
    [ "$pkg" = virglrenderer-bin ] && { echo "!! virglrenderer-bin not found in Termux index"; exit 1; }
    echo "   (skipping $pkg: not a real package in the index)"
    continue
  fi
  echo ">> $pkg ($(field "$pkg" Version)): $f"
  curl -fsSL "$REPO/$f" -o "$work/$pkg.deb"
  mkdir -p "$work/x/$pkg"
  (cd "$work/x/$pkg" && ar x "../../$pkg.deb" && tar xf data.tar.*)
  deps=$(field "$pkg" Depends)
  IFS=',' read -ra parts <<< "$deps"
  for d in "${parts[@]}"; do
    d=${d%%|*}; d=${d%%(*}; d=$(echo "$d" | xargs)
    [ -n "$d" ] && queue+=("$d")
  done
done

# Every library file the packages brought, by name (versioned names too).
declare -A where=()
while IFS= read -r -d '' lib; do
  where[$(basename "$lib")]=$lib
done < <(find "$work/x" \( -type f -o -type l \) -name 'lib*.so*' -print0)

rdname() { # libfoo.so.1 → librdv_foo.so
  local n=${1%%.so*}
  echo "librdv_${n#lib}.so"
}

server=$(find "$work/x" -path "*/libexec/virglrenderer/virgl_test_server" | head -1)
render=$(find "$work/x" -path "*/libexec/virglrenderer/virgl_render_server" | head -1)
[ -n "$server" ] && [ -n "$render" ] || { echo "!! virgl servers missing from virglrenderer-bin"; exit 1; }

OUT=$work/out # staged: nothing half-done lands in jniLibs if a step fails
mkdir -p "$OUT"
declare -A copied=()
todo=("$server|libvirgl_test_server.so" "$render|libvirgl_render_server.so")
while [ ${#todo[@]} -gt 0 ]; do
  item=${todo[0]}; todo=("${todo[@]:1}")
  src=${item%%|*}; dst=${item#*|}
  [ -n "${copied[$dst]:-}" ] && continue
  copied[$dst]=1
  cp -L "$src" "$OUT/$dst"
  chmod 755 "$OUT/$dst"
  patchelf --remove-rpath "$OUT/$dst" 2>/dev/null || true
  case "$dst" in librdv_*) patchelf --set-soname "$dst" "$OUT/$dst" ;; esac
  for n in $(readelf -d "$OUT/$dst" | awk '/NEEDED/{gsub(/[\[\]]/,"",$5); print $5}'); do
    [[ "$ANDROID_LIBS" == *" $n "* ]] && continue
    lib=${where[$n]:-}
    [ -n "$lib" ] || { echo "!! $dst needs $n, which no package brought and Android doesn't have"; exit 1; }
    new=$(rdname "$n")
    patchelf --replace-needed "$n" "$new" "$OUT/$dst"
    todo+=("$lib|$new")
  done
done

echo ">> GPU server files:"
for f in "${!copied[@]}"; do
  printf '   %-34s %8s  needs:' "$f" "$(du -h "$OUT/$f" | cut -f1)"
  readelf -d "$OUT/$f" | awk '/NEEDED/{gsub(/[\[\]]/,"",$5); printf " %s", $5}'
  echo
done

# Licenses of what ships (virglrenderer and libepoxy are MIT; the rest per package).
mkdir -p "$ROOT/runedroid/src/main/assets/licenses/gpu-server"
find "$work/x" -path '*/share/doc/*' -type f \( -iname 'COPYING*' -o -iname 'LICENSE*' -o -iname 'copyright' \) \
  -exec sh -c 'pkg=$(echo "$1" | sed -E "s#.*/x/([^/]+)/.*#\1#"); cp "$1" "$2/$pkg-$(basename "$1")"' _ {} "$ROOT/runedroid/src/main/assets/licenses/gpu-server" \;
mkdir -p "$DEST"
cp "$OUT"/*.so "$DEST/"
echo ">> GPU server ready in $DEST"
