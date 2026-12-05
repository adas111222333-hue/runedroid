#!/usr/bin/env bash
# Runs inside the arm64 Debian container. Not meant to be run on its own.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive

RUNTIME=(
  openjdk-21-jre ca-certificates ca-certificates-java curl procps netbase
  xkb-data fontconfig fonts-dejavu-core
  libxtst6 libxi6 libxrender1 libxext6 libxrandr2 libxxf86vm1 libxfixes3
  libx11-xcb1 libxcb-dri3-0 libxcb-present0 libxcb-sync1 libxcb-xfixes0
  libxcb-randr0 libxcb-glx0 libxcb-shm0 libxshmfence1 libdrm2
  libexpat1 libzstd1 zlib1g libvulkan1
  libgl1 libegl1 libgles2 libglx-mesa0 libgl1-mesa-dri
  mesa-utils vulkan-tools
)
BUILD=(
  build-essential ninja-build pkg-config python3-pip python3-mako python3-yaml git
  python3-packaging glslang-tools bison flex xz-utils
  libdrm-dev libx11-dev libxext-dev libxfixes-dev libxcb1-dev libxcb-dri3-dev
  libxcb-present-dev libxcb-shm0-dev libxcb-randr0-dev libxcb-xfixes0-dev
  libxcb-sync-dev libxcb-glx0-dev libx11-xcb-dev libxshmfence-dev libxxf86vm-dev
  libxrandr-dev libexpat1-dev zlib1g-dev libzstd-dev libvulkan-dev libglvnd-dev
  libasound2-dev
)

apt-get update
apt-get install -y --no-install-recommends "${RUNTIME[@]}" "${BUILD[@]}"
# Tiny window manager that keeps the RuneLite window maximized. Optional: the start script
# copes without it, so a missing package must not break the whole build.
apt-get install -y --no-install-recommends matchbox-window-manager \
  || echo "!! matchbox-window-manager not available, windows won't auto-maximize"

# ---------------------------------------------------------------- Mesa (Turnip + Venus + Zink)
# Turnip drives Adreno GPUs directly; Venus ("virtio") reaches the phone's own Vulkan driver
# through the app's GPU server, for Mali and other GPUs.
pip3 install --break-system-packages 'meson>=1.4'
if [ "${MESA_VERSION:-latest}" = latest ]; then
  MESA_VERSION=$(curl -fsSL https://archive.mesa3d.org/ \
    | grep -oE 'mesa-[0-9]+\.[0-9]+\.[0-9]+\.tar\.xz' \
    | sed -E 's/^mesa-(.*)\.tar\.xz$/\1/' | sort -uV | tail -1)
fi
echo ">> Building Mesa $MESA_VERSION"
curl -fsSL "https://archive.mesa3d.org/mesa-$MESA_VERSION.tar.xz" | tar -xJ -C /tmp
cd "/tmp/mesa-$MESA_VERSION"
python3 /build/mesa-patches/venus-format-chain.py "$PWD"   # Android GPU server reply order
python3 /build/mesa-patches/st-no-blit-transfer.py "$PWD"  # RD_NO_BLIT_TRANSFER (phone-driver path)
meson setup build \
  --prefix=/opt/mesa --libdir=lib --buildtype=release \
  -Dgallium-drivers=zink \
  -Dvulkan-drivers=freedreno,virtio \
  -Dfreedreno-kmds=kgsl \
  -Dplatforms=x11 \
  -Dglx=dri -Degl=enabled -Dglvnd=enabled \
  -Dgles1=disabled -Dgles2=enabled \
  -Dllvm=disabled -Dvalgrind=disabled -Dlibunwind=disabled
ninja -C build install
cd /
rm -rf "/tmp/mesa-$MESA_VERSION"

# ---------------------------------------------------------------- RuneLite launcher
mkdir -p /opt/runelite
jar_url=$(curl -fsSL https://api.github.com/repos/runelite/launcher/releases/latest \
  | grep -oE '"browser_download_url": *"[^"]+\.jar"' | head -1 | sed -E 's/.*"(https[^"]+)"/\1/')
[ -n "$jar_url" ] || { echo "!! Could not find RuneLite launcher jar"; exit 1; }
echo ">> RuneLite launcher: $jar_url"
curl -fsSL -o /opt/runelite/RuneLite.jar "$jar_url"

# ---------------------------------------------------------------- RuneDroid bits
# Sound device that tells the game truthfully how much sound is still waiting (see the file).
# Optional: without it start-runelite.sh uses the plain pipe as before.
alsa_dir="/usr/lib/$(gcc -print-multiarch)/alsa-lib"
mkdir -p "$alsa_dir"
gcc -O2 -Wall -DPIC -shared -fPIC -o "$alsa_dir/libasound_module_pcm_runedroid.so" \
  /build/alsa/runedroid_pcm.c -lasound \
  || echo "!! RuneDroid sound device not built: sound uses the plain pipe"

mkdir -p /opt/runedroid/proc /root/.runelite
install -m 755 /build/start-runelite.sh /opt/runedroid/start-runelite.sh
cp /build/proc/* /opt/runedroid/proc/
cat > /etc/runedroid-release <<REL
built=$(date -u +%Y-%m-%dT%H:%MZ)
mesa=$MESA_VERSION
java=$(java -version 2>&1 | head -1)
runelite_launcher=$jar_url
REL
cat /etc/runedroid-release

# ---------------------------------------------------------------- slim down
apt-get purge -y "${BUILD[@]}"
apt-get autoremove --purge -y
pip3 cache purge 2>/dev/null || true
apt-get clean
rm -rf /var/lib/apt/lists/* /usr/share/doc/* /usr/share/man/* /usr/share/info/* \
       /usr/share/locale/* /var/cache/* /root/.cache /tmp/*
# Purging python3-pip leaves meson's site-packages behind; drop it too.
rm -rf /usr/local/lib/python3*/dist-packages/meson* /usr/local/bin/meson

# ---------------------------------------------------------------- sanity check
# Mesa's own libs live in /opt/mesa/lib, which start-runelite.sh puts on LD_LIBRARY_PATH.
missing=$(find /opt/mesa -name '*.so*' -type f -exec env LD_LIBRARY_PATH=/opt/mesa/lib ldd {} \; 2>/dev/null | grep 'not found' | sort -u || true)
if [ -n "$missing" ]; then
  echo "!! Mesa lost runtime libraries during cleanup:"; echo "$missing"; exit 1
fi
ls /opt/mesa/share/vulkan/icd.d/ /opt/mesa/lib/dri/ | head -20
echo ">> rootfs done"
