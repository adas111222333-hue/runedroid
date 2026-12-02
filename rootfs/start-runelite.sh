#!/bin/bash
# Started by RuneDroid inside proot. Settings arrive as RD_* env vars from the app.
set -u
export DISPLAY=${DISPLAY:-:0}
export XDG_RUNTIME_DIR=/tmp/runtime-root
mkdir -p "$XDG_RUNTIME_DIR" && chmod 700 "$XDG_RUNTIME_DIR"
cd /root

echo "== start-runelite.sh ($(cat /etc/runedroid-release 2>/dev/null | tr '\n' ' '))"
# Which CPU cores Android lets the game use (Android can keep apps off the fastest ones).
echo "== CPU: $(nproc) of $(nproc --all) cores usable ($(awk '/^Cpus_allowed_list/{print $2}' /proc/self/status 2>/dev/null)), cpuset $(cat /proc/self/cpuset 2>/dev/null || echo '?')"

# The X server starts us right after it opens its socket; give it a moment anyway.
for _ in $(seq 1 50); do [ -S /tmp/.X11-unix/X0 ] && break; sleep 0.1; done

use_gpu=0
if [ "${RD_RENDERER:-gpu}" = gpu ]; then
  if [ ! -e /dev/kgsl-3d0 ]; then
    echo "!! /dev/kgsl-3d0 not found – this device has no Adreno KGSL GPU node, using CPU rendering"
  elif [ ! -d /opt/mesa ]; then
    echo "!! /opt/mesa missing – update the environment, using CPU rendering"
  else
    use_gpu=1
  fi
fi

if [ $use_gpu = 1 ]; then
  icd=$(ls /opt/mesa/share/vulkan/icd.d/freedreno_icd.*.json 2>/dev/null | head -1)
  egl=$(ls /opt/mesa/share/glvnd/egl_vendor.d/*mesa*.json 2>/dev/null | head -1)
  export LD_LIBRARY_PATH=/opt/mesa/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
  export LIBGL_DRIVERS_PATH=/opt/mesa/lib/dri
  export VK_ICD_FILENAMES=$icd VK_DRIVER_FILES=$icd
  [ -n "$egl" ] && export __EGL_VENDOR_LIBRARY_FILENAMES=$egl
  export __GLX_VENDOR_LIBRARY_NAME=mesa
  export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
  export TU_DEBUG=${TU_DEBUG:-noconform}   # expose everything the Adreno can do
  export MESA_NO_ERROR=1
  export vblank_mode=0                     # RuneLite's own FPS target does the limiting
  if [ "${RD_GLTHREAD:-0}" = 1 ]; then
    export mesa_glthread=true              # Settings → GL threading: GL calls on their own thread
  fi
  if [ "${RD_PRESENT:-compat}" = compat ]; then
    export MESA_VK_WSI_DEBUG=sw            # copy frames via X11 instead of DRI3 buffers
  fi
else
  export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe
fi

# Quick look at what the GPU stack actually gives us – the first thing to check when the
# GPU plugin won't turn on or it's slow. Also saved to /tmp so the app's "Share log" can put it first.
# ---------------------------------------------------------------- pick a working Zink setup
# Mesa can reach Zink through several paths (DRI3, or software "kopper" presentation when DRI3
# isn't there, which is the case with Termux:X11). Which one works depends on the Mesa version
# and the device, so try the known combos and keep the first one that gives a Zink renderer.
zink_combo=""
rm -f /tmp/runedroid-zink-probe.txt
probe_combo() {  # args: env-style list; prints renderer line
  env "$@" timeout 15 glxinfo -B 2>/dev/null | grep -m1 "OpenGL renderer string"
}
if [ $use_gpu = 1 ] && command -v glxinfo >/dev/null; then
  # kopper-dri2 is what works with Termux:X11 (Adreno 840, Mesa 26.3); the rest are fallbacks.
  # Whatever worked last time on this device is tried first.
  combos=(
    "kopper-dri2|LIBGL_KOPPER_DRI2=1"
    "base|"
    "always-software|LIBGL_ALWAYS_SOFTWARE=1"
    "no-dri3|LIBGL_DRI3_DISABLE=1"
    "sw-gallium-zink|LIBGL_ALWAYS_SOFTWARE=1 -u MESA_LOADER_DRIVER_OVERRIDE"
    "direct-present|-u MESA_VK_WSI_DEBUG"
    "direct-no-dri3|-u MESA_VK_WSI_DEBUG LIBGL_DRI3_DISABLE=1"
    "direct-always-software|-u MESA_VK_WSI_DEBUG LIBGL_ALWAYS_SOFTWARE=1"
  )
  {
  echo "== Probing Zink setups"
  last=$(cat /root/.runedroid-zink 2>/dev/null)
  if [ -n "$last" ]; then
    for c in "${combos[@]}"; do [ "${c%%|*}" = "$last" ] && combos=("$c" "${combos[@]}") && break; done
  fi
  for c in "${combos[@]}"; do
    name=${c%%|*}; vars=${c#*|}
    # shellcheck disable=SC2086
    r=$(probe_combo $vars)
    echo "   $name: ${r:-no context}"
    if echo "$r" | grep -qi zink; then
      zink_combo=$name
      [ "$name" = "$last" ] && zink_first_try=1
      break
    fi
  done
  if [ -n "$zink_combo" ]; then
    echo "== Using Zink setup: $zink_combo"
    echo "$zink_combo" > /root/.runedroid-zink
    for v in $vars; do
      case "$v" in
        -u) unset_next=1 ;;
        *) if [ -n "${unset_next:-}" ]; then unset "$v"; unset_next=; else export "$v"; fi ;;
      esac
    done
  else
    echo "!! No Zink setup worked. Raw Mesa output for the default one:"
    timeout 15 glxinfo -B 2>&1 | sort | uniq -c | sort -rn | head -30 | sed 's/^/   /'
    echo "!! GPU plugin won't work until this is fixed - the game itself still runs (CPU)."
  fi
  } > /tmp/runedroid-zink-probe.txt 2>&1   # braces, not a subshell: the exports above stick
  cat /tmp/runedroid-zink-probe.txt
fi

gpu_check() {
  [ -f /tmp/runedroid-zink-probe.txt ] && cat /tmp/runedroid-zink-probe.txt
  echo "== GPU check (renderer=${RD_RENDERER:-gpu}, present=${RD_PRESENT:-compat}, use_gpu=$use_gpu, zink setup=${zink_combo:-none})"
  ls -l /dev/kgsl-3d0 2>&1 | sed 's/^/   /'
  echo "   mesa: $(ls /opt/mesa/lib/libgallium-* 2>/dev/null | head -1)"
  if [ $use_gpu = 1 ] && command -v vulkaninfo >/dev/null; then
    timeout 20 vulkaninfo --summary 2>&1 \
      | grep -iE "deviceName|driverName|driverInfo|apiVersion|error|fail" | head -12 | sed 's/^/   vk: /'
  fi
  if command -v glxinfo >/dev/null; then
    # With the settings the game uses (zink when GPU is on). LIBGL_DEBUG shows why DRI3 fails.
    LIBGL_DEBUG=verbose timeout 20 glxinfo 2>&1 \
      | grep -iE "OpenGL renderer|core profile version|OpenGL version|GLX Visuals|GLXFBConfigs|error|fail|DRI3|libGL|MESA|zink|kopper" \
      | sort | uniq -c | sort -rn | head -25 | sed 's/^/   gl: /'
    # Same thing with plain CPU rendering: tells us whether X/GLX itself is fine.
    env -u MESA_LOADER_DRIVER_OVERRIDE -u GALLIUM_DRIVER -u LD_LIBRARY_PATH -u LIBGL_DRIVERS_PATH \
        -u __GLX_VENDOR_LIBRARY_NAME LIBGL_ALWAYS_SOFTWARE=1 timeout 20 glxinfo 2>&1 \
      | grep -iE "OpenGL renderer|GLX Visuals|GLXFBConfigs|error" | head -5 | sed 's/^/   cpu-gl: /'
  fi
  echo "== end GPU check"
}
# The full check (vulkaninfo + 2x glxinfo) costs a few seconds, so it only runs when something
# is off: first launch on a device, the remembered setup failed, or verbose log is on.
if [ "${RD_DEBUG:-0}" = 1 ] || [ "$use_gpu" != 1 ] || [ -z "$zink_combo" ] || [ "${zink_first_try:-0}" != 1 ]; then
  gpu_check > /tmp/runedroid-gpu-check.txt 2>&1
  sed -n '/== GPU check/,$p' /tmp/runedroid-gpu-check.txt
else
  { cat /tmp/runedroid-zink-probe.txt; echo "== GPU check skipped (remembered setup works; turn on Verbose log for the full check)"; } \
    > /tmp/runedroid-gpu-check.txt
fi

# Keep RuneLite maximized (and following screen rotation). Without a window manager X just
# opens it at its default size in the top-left corner.
if command -v matchbox-window-manager >/dev/null; then
  matchbox-window-manager -use_titlebar no >/dev/null 2>&1 &
  echo "== Window manager: matchbox"
else
  echo "!! No window manager in this environment (Update environment to get one) - window won't auto-maximize"
fi

# ---------------------------------------------------------------- sound
# ALSA's default device converts whatever the game plays to 48 kHz stereo 16-bit and writes it
# into a pipe the app reads and plays through Android (AudioBridge). Sound off = silent device,
# so the game doesn't complain about a missing sound card.
if [ "${RD_SOUND:-1}" = 1 ] && [ -p /tmp/runedroid-audio.fifo ]; then
  cat > /etc/asound.conf <<'ASOUND'
pcm.!default {
    type plug
    slave {
        pcm "runedroid"
        format S16_LE
        rate 48000
        channels 2
    }
}
pcm.runedroid {
    type file
    slave.pcm "null"
    file "/tmp/runedroid-audio.fifo"
    format "raw"
}
ASOUND
  echo "== Sound: on"
else
  cat > /etc/asound.conf <<'ASOUND'
pcm.!default {
    type plug
    slave.pcm "null"
}
ASOUND
  echo "== Sound: off"
fi

# Java needs to know the window manager doesn't reparent windows (matchbox doesn't); without it
# RuneLite's GPU plugin can fail with "unable to find a fb config" and the canvas can stay
# at its old size after the window is maximized.
export _JAVA_AWT_WM_NONREPARENTING=1

# ---------------------------------------------------------------- notifications
# RuneLite's notifier runs notify-send on Linux. This one drops each notification into
# /tmp/rd-notify, which the app watches and turns into Android notifications.
cat > /usr/local/bin/notify-send <<'NOTIFY'
#!/bin/bash
case "$1" in --version|-v) echo "notify-send 0.8.3 (RuneDroid bridge)"; exit 0 ;; esac
pos=()
while [ $# -gt 0 ]; do
  case "$1" in
    -u|-t|-a|-i|-c|-h|-A|-r|--urgency|--expire-time|--app-name|--icon|--category|--hint|--action|--replace-id) shift 2 ;;
    -*) shift ;;
    *) pos+=("$1"); shift ;;
  esac
done
[ ${#pos[@]} -eq 0 ] && exit 0
dir=/tmp/rd-notify
mkdir -p "$dir"
f="$dir/n-$(date +%s%N)"
if [ ${#pos[@]} -eq 1 ]; then title="RuneLite"; body="${pos[0]}"; else title="${pos[0]}"; body="${pos[*]:1}"; fi
printf '%s\n%s' "$title" "$body" > "$f.tmp" && mv "$f.tmp" "$f.txt"
NOTIFY
chmod 755 /usr/local/bin/notify-send

# ---------------------------------------------------------------- links
# RuneLite opens links (wiki lookups, plugin pages, RuneLite account login) with xdg-open on
# Linux. This one hands web links to the app, which opens them in the Android browser.
cat > /usr/local/bin/xdg-open <<'XDGOPEN'
#!/bin/bash
url="${1:-}"
case "$url" in
  http://*|https://*|HTTP://*|HTTPS://*) ;;
  *) echo "xdg-open (RuneDroid): only web links can be opened on Android" >&2; exit 3 ;;
esac
dir=/tmp/rd-open
mkdir -p "$dir"
f="$dir/o-$(date +%s%N)"
printf '%s' "$url" > "$f.tmp" && mv "$f.tmp" "$f.txt"
XDGOPEN
chmod 755 /usr/local/bin/xdg-open

# ---------------------------------------------------------------- Java memory
# The RuneLite launcher starts the game with its own -Xmx768m. It appends RUNELITE_VMARGS after
# that (launcher source: Launcher.getJvmArgs), so the heap size from RuneDroid's settings wins.
export RUNELITE_VMARGS="-Xmx${RD_HEAP:-1024m}"
# Clean up the file an earlier RuneDroid version wrote in the wrong place.
grep -qs '^{"jvmArguments":\["-Xmx[0-9]*[mg]"\]' /root/.runelite/settings.json && rm -f /root/.runelite/settings.json

# Applies to the launcher JVM and the client JVM it may start.
export JAVA_TOOL_OPTIONS="-Xmx${RD_HEAP:-1024m} -Dsun.java2d.uiScale=${RD_UI_SCALE:-1} -Dsun.java2d.opengl=false -Dsun.java2d.xrender=true -Dawt.useSystemAAFontSettings=on ${RD_EXTRA_JVM:-}"

[ -f /root/.runelite/credentials.properties ] && echo "== Using saved Jagex Account login"

# ---------------------------------------------------------------- faster startup
# Settings → Faster startup (on by default):
#  - The launcher runs the game in its own Java process (--launch-mode=REFLECT, an official
#    launcher option) instead of starting a second one. In that mode it can't hand the game the
#    Java options it normally would, so they're given here (same as in the log's "vmargs" line).
#  - Java keeps a class cache (CDS archive) of what RuneLite loads and maps it in next time
#    instead of loading those classes again. It rebuilds itself when RuneLite updates.
launch=()
if [ "${RD_FAST_START:-1}" = 1 ]; then
  jhome=$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")
  # The class cache builds on Java's own base archive; make it once if this Java has none.
  if [ ! -f "$jhome/lib/server/classes.jsa" ]; then
    echo "== Preparing Java's class cache (only once)"
    java -Xshare:dump >/dev/null 2>&1 || true
  fi
  mkdir -p /root/.cache/runedroid
  launch=(-Xss2m -XX:CompileThreshold=1500
          --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED
          -XX:ErrorFile=/root/.runelite/logs/jvm_crash_pid_%p.log)
  if [ -f "$jhome/lib/server/classes.jsa" ]; then
    launch+=(-XX:SharedArchiveFile=/root/.cache/runedroid/runelite.jsa -XX:+AutoCreateSharedArchive)
  fi
  echo "== Faster startup: one Java process$([ -f "$jhome/lib/server/classes.jsa" ] && echo ", class cache")"
fi

echo "== Launching RuneLite"
if [ "${RD_FAST_START:-1}" = 1 ]; then
  java "${launch[@]}" -jar /opt/runelite/RuneLite.jar --launch-mode=REFLECT
else
  java -jar /opt/runelite/RuneLite.jar
fi
code=$?

# Without faster startup the launcher starts the game as a separate Java process and exits.
# We're the process the X server watches, so stay alive until the game itself closes.
sleep 2
if pgrep -f net.runelite.client.RuneLite >/dev/null; then
  echo "== Launcher handed off to the game client"
  while pgrep -f net.runelite.client.RuneLite >/dev/null; do sleep 1; done
fi
echo "== RuneLite closed (launcher exit code $code)"
