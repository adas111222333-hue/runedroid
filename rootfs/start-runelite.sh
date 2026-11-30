#!/bin/bash
# Started by RuneDroid inside proot. Settings arrive as RD_* env vars from the app.
set -u
export DISPLAY=${DISPLAY:-:0}
cd /root

echo "== start-runelite.sh ($(cat /etc/runedroid-release 2>/dev/null | tr '\n' ' '))"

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
  if [ "${RD_PRESENT:-compat}" = compat ]; then
    export MESA_VK_WSI_DEBUG=sw            # copy frames via X11 instead of DRI3 buffers
  fi
else
  export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe
fi

# Quick look at what the GPU stack actually gives us – the first thing to check when the
# GPU plugin won't turn on or it's slow.
echo "== GPU check (renderer=${RD_RENDERER:-gpu}, present=${RD_PRESENT:-compat})"
ls -l /dev/kgsl-3d0 2>&1 | sed 's/^/   /'
if [ $use_gpu = 1 ] && command -v vulkaninfo >/dev/null; then
  timeout 15 vulkaninfo --summary 2>&1 \
    | grep -iE "deviceName|driverName|driverInfo|apiVersion|error|ERROR|fail" | head -12 | sed 's/^/   vk: /'
fi
if command -v glxinfo >/dev/null; then
  timeout 15 glxinfo -B 2>&1 \
    | grep -iE "OpenGL renderer|core profile version|OpenGL version|error|fail|MESA" | head -12 | sed 's/^/   gl: /'
  # How many window configs GLX offers (0 here = RuneLite's "unable to find a fb config").
  timeout 15 glxinfo 2>/dev/null | grep -iE "GLX Visuals|GLXFBConfigs" | sed 's/^/   gl: /'
fi
echo "== end GPU check"

# Keep RuneLite maximized (and following screen rotation). Without a window manager X just
# opens it at its default size in the top-left corner.
if command -v matchbox-window-manager >/dev/null; then
  matchbox-window-manager -use_titlebar no >/dev/null 2>&1 &
  echo "== Window manager: matchbox"
else
  echo "!! No window manager in this environment (Update environment to get one) - window won't auto-maximize"
fi

# Java needs to know the window manager doesn't reparent windows (matchbox doesn't); without it
# RuneLite's GPU plugin can fail with "unable to find a fb config" and the canvas can stay
# at its old size after the window is maximized.
export _JAVA_AWT_WM_NONREPARENTING=1

# Applies to the launcher JVM and the client JVM it may start.
export JAVA_TOOL_OPTIONS="-Xmx${RD_HEAP:-1024m} -Dsun.java2d.uiScale=${RD_UI_SCALE:-1} -Dsun.java2d.opengl=false -Dsun.java2d.xrender=true -Dawt.useSystemAAFontSettings=on ${RD_EXTRA_JVM:-}"

[ -f /root/.runelite/credentials.properties ] && echo "== Using saved Jagex Account login"

echo "== Launching RuneLite"
java -jar /opt/runelite/RuneLite.jar
code=$?

# The launcher starts the actual game as a separate Java process and then exits.
# We're the process the X server watches, so stay alive until the game itself closes.
sleep 2
if pgrep -f net.runelite.client.RuneLite >/dev/null; then
  echo "== Launcher handed off to the game client"
  while pgrep -f net.runelite.client.RuneLite >/dev/null; do sleep 1; done
fi
echo "== RuneLite closed (launcher exit code $code)"
