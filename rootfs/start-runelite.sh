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
venus=0
venus_icd=$(ls /opt/mesa/share/vulkan/icd.d/virtio_icd.*.json 2>/dev/null | head -1)
if [ "${RD_VENUS:-0}" = 1 ]; then
  # Phones without Adreno (or "Phone's own GPU driver" in Settings): the app runs a GPU server
  # on the Android side with the phone's own Vulkan driver; Mesa's Venus driver talks to it
  # over /tmp/.virgl_test and Zink puts OpenGL on top, like with Turnip.
  if [ -z "$venus_icd" ]; then
    echo "!! This environment has no Venus driver yet - update it on the main screen. Using CPU rendering"
  elif [ ! -S /tmp/.virgl_test ]; then
    echo "!! GPU server socket missing, using CPU rendering"
  else
    use_gpu=1; venus=1
    echo "== GPU: the phone's own driver through Venus (GPU server)"
  fi
elif [ "${RD_RENDERER:-gpu}" = gpu ]; then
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
  if [ $venus = 1 ]; then
    icd=$venus_icd
    export VN_DEBUG=vtest VTEST_SOCKET_NAME=/tmp/.virgl_test
    # GPU-side uploads from pixel buffers come out empty on this path (RuneLite's interface
    # went missing); use Mesa's plain upload instead (rootfs/mesa-patches/st-no-blit-transfer.py).
    export RD_NO_BLIT_TRANSFER=1
  fi
  egl=$(ls /opt/mesa/share/glvnd/egl_vendor.d/*mesa*.json 2>/dev/null | head -1)
  export LD_LIBRARY_PATH=/opt/mesa/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
  export LIBGL_DRIVERS_PATH=/opt/mesa/lib/dri
  export VK_ICD_FILENAMES=$icd VK_DRIVER_FILES=$icd
  [ -n "$egl" ] && export __EGL_VENDOR_LIBRARY_FILENAMES=$egl
  export __GLX_VENDOR_LIBRARY_NAME=mesa
  export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
  [ $venus = 1 ] || export TU_DEBUG=${TU_DEBUG:-noconform}   # expose everything the Adreno can do
  export MESA_NO_ERROR=1
  export vblank_mode=0                     # RuneLite's own FPS target does the limiting
  if [ "${RD_GLTHREAD:-0}" = 1 ]; then
    export mesa_glthread=true              # Settings → GL threading: GL calls on their own thread
  fi
  case "${RD_PRESENT:-compat}" in
    compat) export MESA_VK_WSI_DEBUG=sw ;;        # copy frames via X11 instead of DRI3 buffers
    # Same, but each frame is sent to the X server as data instead of shared memory the game
    # keeps drawing into: no chance of the screen showing a frame that's half redrawn or old.
    copy) export MESA_VK_WSI_DEBUG=sw,noshm ;;
  esac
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
  echo "== GPU check (renderer=${RD_RENDERER:-gpu}, present=${RD_PRESENT:-compat}, use_gpu=$use_gpu, venus=$venus, zink setup=${zink_combo:-none})"
  ls -l /dev/kgsl-3d0 2>&1 | sed 's/^/   /'
  echo "   mesa: $(ls /opt/mesa/lib/libgallium-* 2>/dev/null | head -1)"
  if [ $use_gpu = 1 ] && command -v vulkaninfo >/dev/null; then
    timeout 20 vulkaninfo --summary 2>&1 \
      | grep -iE "deviceName|driverName|driverInfo|apiVersion|error|fail" | head -12 | sed 's/^/   vk: /'
    if [ $venus = 1 ]; then
      # Phone-driver path: texel buffer limits (Mesa's GPU-side texture uploads depend on them).
      timeout 30 vulkaninfo 2>/dev/null | grep -E 'maxTexelBufferElements|minTexelBufferOffsetAlignment' \
        | sed 's/^[[:space:]]*/   vk: /'
    fi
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
# Two clients (Settings → Two clients, with a second character logged in): no window manager;
# the app places the windows itself (XTiler) and moves the keyboard to the one you touch.
# Play asks which character(s) to start; quick settings opens and closes them later.
dual=0
if [ "${RD_DUAL:-0}" = 1 ] && [ -s /root/.runelite/credentials-2.properties ]; then
  dual=1
  echo "== Two clients: windows placed by RuneDroid"
elif command -v matchbox-window-manager >/dev/null; then
  matchbox-window-manager -use_titlebar no >/dev/null 2>&1 &
  echo "== Window manager: matchbox"
else
  echo "!! No window manager in this environment (Update environment to get one) - window won't auto-maximize"
fi

# ---------------------------------------------------------------- sound
# ALSA's default device converts whatever the game plays to 48 kHz stereo 16-bit and writes it
# into a pipe the app reads and plays through Android (AudioBridge). Sound off = silent device,
# so the game doesn't complain about a missing sound card.
#
# RuneDroid's own ALSA device (rootfs/alsa/runedroid_pcm.c, in newer environments) tells the
# game how much sound is really still waiting; ALSA's file plugin on "null" said it was all played
# at once, so the game's sound code blocked on the full pipe while holding its lock (lag spikes
# with sound on) and, with sound off, made sound ~30x faster than real time for nothing.
# alsa_cfg <fifo or empty> prints a config for it.
rd_alsa=$(ls /usr/lib/*/alsa-lib/libasound_module_pcm_runedroid.so 2>/dev/null | head -1)
alsa_cfg() {
  printf 'pcm.!default {\n    type plug\n    slave {\n        pcm "rdout"\n        format S16_LE\n        rate 48000\n        channels 2\n    }\n}\n'
  if [ -n "$1" ]; then
    printf 'pcm.rdout {\n    type runedroid\n    file "%s"\n}\n' "$1"
  else
    printf 'pcm.rdout {\n    type runedroid\n}\n' # silence at real speed
  fi
}
if [ -n "$rd_alsa" ]; then
  if [ "${RD_SOUND:-1}" = 1 ] && [ -p /tmp/runedroid-audio.fifo ]; then
    alsa_cfg /tmp/runedroid-audio.fifo > /etc/asound.conf
    echo "== Sound: on"
  else
    alsa_cfg "" > /etc/asound.conf
    echo "== Sound: off"
  fi
elif [ "${RD_SOUND:-1}" = 1 ] && [ -p /tmp/runedroid-audio.fifo ]; then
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
# Two clients always use the one-process mode: the second client's own home folder (below) is
# set with -Duser.home, which only reaches the game when it runs in the launcher's process.
reflect=0
[ "${RD_FAST_START:-1}" = 1 ] && reflect=1
[ "$dual" = 1 ] && reflect=1
jflags=()
cds=0
if [ "$reflect" = 1 ]; then
  jflags=(-Xss2m -XX:CompileThreshold=1500
          --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED)
fi
if [ "${RD_FAST_START:-1}" = 1 ]; then
  jhome=$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")
  # The class cache builds on Java's own base archive; make it once if this Java has none.
  if [ ! -f "$jhome/lib/server/classes.jsa" ]; then
    echo "== Preparing Java's class cache (only once)"
    java -Xshare:dump >/dev/null 2>&1 || true
  fi
  mkdir -p /root/.cache/runedroid
  [ -f "$jhome/lib/server/classes.jsa" ] && cds=1
  echo "== Faster startup: one Java process$([ "$cds" = 1 ] && echo ", class cache")"
fi

# Java options for client number $1 (1 or 2): its crash log and class cache are its own.
client_flags() {
  local home=/root
  [ "$1" = 2 ] && home=/root/.rd-client2
  [ ${#jflags[@]} -gt 0 ] && printf '%s\n' "${jflags[@]}"
  [ "$reflect" = 1 ] && printf '%s\n' "-XX:ErrorFile=$home/.runelite/logs/jvm_crash_pid_%p.log"
  if [ "$cds" = 1 ]; then
    if [ "$1" = 2 ]; then printf '%s\n' "-XX:SharedArchiveFile=/root/.cache/runedroid/runelite-2.jsa"
    else printf '%s\n' "-XX:SharedArchiveFile=/root/.cache/runedroid/runelite.jsa"; fi
    printf '%s\n' "-XX:+AutoCreateSharedArchive"
  fi
}

echo "== Launching RuneLite"
if [ "$dual" != 1 ]; then
  # The UI scale it runs at: the app's interface zones are kept in game pixels (see Zones.java).
  printf '%s\n' "${RD_UI_SCALE:-1}" > /tmp/rd-uiscale-1
  if [ "$reflect" = 1 ]; then
    mapfile -t f1 < <(client_flags 1)
    java "${f1[@]}" -jar /opt/runelite/RuneLite.jar --launch-mode=REFLECT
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
  exit 0
fi

# ---------------------------------------------------------------- two clients
# You pick which characters play: the app writes the wanted clients ("1", "2" or "12") into
# /tmp/rd-clients-want (Play's choice first, quick settings later) and this loop starts and closes
# them to match. What's running goes to /tmp/rd-clients-running ("s" after a number = still
# starting). The session ends once no client is running or wanted.
want=/tmp/rd-clients-want
state=/tmp/rd-clients-running
h2=/root/.rd-client2
case "${RD_START:-12}" in 1|2|12) printf '%s\n' "${RD_START:-12}" > "$want" ;; *) echo 12 > "$want" ;; esac
rm -f "$state"

# The second client's own home: everything is shared with the first (plugins, profiles,
# downloads, settings) except its login, its logs, and its sound, which goes into its own pipe
# (the app plays both pipes; quick settings → Sound picks which ones you hear).
prepare_client2() {
  mkdir -p "$h2/.runelite" /root/.runelite/screenshots # shared, so the app finds both clients' screenshots
  local f n
  for f in /root/.runelite/* /root/.runelite/.[!.]*; do
    [ -e "$f" ] || continue
    n=$(basename "$f")
    case "$n" in credentials.properties|credentials-2.properties|logs) continue ;; esac
    if [ -e "$h2/.runelite/$n" ] && [ ! -L "$h2/.runelite/$n" ]; then continue; fi
    ln -sfn "$f" "$h2/.runelite/$n"
  done
  install -m 600 /root/.runelite/credentials-2.properties "$h2/.runelite/credentials.properties"
  if [ -n "$rd_alsa" ]; then
    if [ "${RD_SOUND:-1}" = 1 ] && [ -p /tmp/runedroid-audio-2.fifo ]; then
      alsa_cfg /tmp/runedroid-audio-2.fifo > "$h2/.asoundrc"
    else
      alsa_cfg "" > "$h2/.asoundrc"
    fi
  elif [ "${RD_SOUND:-1}" = 1 ] && [ -p /tmp/runedroid-audio-2.fifo ]; then
    cat > "$h2/.asoundrc" <<'ASOUND'
pcm.!default {
    type plug
    slave {
        pcm "runedroid2"
        format S16_LE
        rate 48000
        channels 2
    }
}
pcm.runedroid2 {
    type file
    slave.pcm "null"
    file "/tmp/runedroid-audio-2.fifo"
    format "raw"
}
ASOUND
  else
    printf 'pcm.!default {\n    type plug\n    slave.pcm "null"\n}\n' > "$h2/.asoundrc"
  fi
}

declare -A pid=() since=() lines=() ready=() closing=()
log_of() { if [ "$1" = 2 ]; then echo "$h2/.runelite/logs/client.log"; else echo /root/.runelite/logs/client.log; fi; }
alive() { [ -n "${pid[$1]:-}" ] && kill -0 "${pid[$1]}" 2>/dev/null; }

# UI scale a client starts with: half a screen's (RD_UI_SCALE) when the other one is open or
# about to start, the whole screen's (RD_UI_SCALE_SOLO) when it's alone. Java can't change it later.
# The app rewrites /tmp/rd-uiscale-solo / -dual when those settings change mid-game.
scale_for() {
  local o=$((3 - $1)) solo dual
  dual=$(cat /tmp/rd-uiscale-dual 2>/dev/null); dual=${dual:-${RD_UI_SCALE:-1}}
  solo=$(cat /tmp/rd-uiscale-solo 2>/dev/null); solo=${solo:-${RD_UI_SCALE_SOLO:-$dual}}
  if alive "$o" || [[ "$w" == *$o* ]]; then echo "$dual"; else echo "$solo"; fi
}

start_client() {
  local n=$1 fl sc opts
  lines[$n]=$(cat "$(log_of "$n")" 2>/dev/null | wc -l)
  mapfile -t fl < <(client_flags "$n")
  sc=$(scale_for "$n")
  printf '%s\n' "$sc" > "/tmp/rd-uiscale-$n"
  opts=${JAVA_TOOL_OPTIONS/-Dsun.java2d.uiScale=${RD_UI_SCALE:-1}/-Dsun.java2d.uiScale=$sc}
  if [ "$n" = 1 ]; then
    echo "== Starting client 1 (UI scale $sc)"
    JAVA_TOOL_OPTIONS="$opts" java "${fl[@]}" -jar /opt/runelite/RuneLite.jar --launch-mode=REFLECT &
  else
    prepare_client2
    echo "== Starting client 2 (UI scale $sc)"
    JAVA_TOOL_OPTIONS="$opts" HOME="$h2" java "${fl[@]}" -Duser.home="$h2" -jar /opt/runelite/RuneLite.jar --launch-mode=REFLECT &
  fi
  pid[$n]=$!
  since[$n]=$SECONDS
  ready[$n]=0
}

# Closing = what closing the window does (RuneLite saves its settings); forced after 20 s.
close_client() {
  local p=${pid[$1]}
  echo "== Closing client $1"
  closing[$1]=1
  kill -TERM "$p" 2>/dev/null
  ( sleep 20; kill -0 "$p" 2>/dev/null && kill -KILL "$p" 2>/dev/null ) &
}

last=""
while :; do
  w=$(tr -dc '12' < "$want" 2>/dev/null)
  for n in 1 2; do
    if alive "$n"; then
      if [ "${ready[$n]}" = 0 ]; then
        if tail -n +"$((lines[$n] + 1))" "$(log_of "$n")" 2>/dev/null | grep -q "Client initialization took" \
            || [ $((SECONDS - since[$n])) -ge 300 ]; then
          ready[$n]=1
        fi
      fi
      [[ "$w" != *$n* ]] && [ -z "${closing[$n]:-}" ] && close_client "$n"
    elif [ -n "${pid[$n]:-}" ]; then
      # It closed (asked to, or by itself): don't start it again unless asked.
      echo "== Client $n closed"
      unset "pid[$n]" "closing[$n]"
      ready[$n]=0
      w=${w//$n/}
      printf '%s\n' "$w" > "$want.tmp" && mv "$want.tmp" "$want"
    elif [[ "$w" == *$n* ]]; then
      # One at a time, so the two launchers never update the same RuneLite files together
      # (up to 5 minutes for a first start that downloads).
      o=$((3 - n))
      if ! alive "$o" || [ "${ready[$o]}" = 1 ]; then start_client "$n"; fi
    fi
  done
  r=""
  for n in 1 2; do
    if alive "$n"; then r+="$n"; [ "${ready[$n]}" = 1 ] || r+="s"; fi
  done
  if [ "$r" != "$last" ]; then
    printf '%s\n' "$r" > "$state.tmp" && mv "$state.tmp" "$state"
    last=$r
  fi
  [ -z "$r" ] && [ -z "$(tr -dc '12' < "$want" 2>/dev/null)" ] && break
  sleep 1
done
kill $(jobs -p) 2>/dev/null
echo "== RuneLite closed (no client left)"
