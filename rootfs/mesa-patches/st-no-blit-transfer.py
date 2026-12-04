#!/usr/bin/env python3
"""OpenGL: RD_NO_BLIT_TRANSFER=1 turns off GPU-side texture uploads from pixel buffers.

With Zink, Mesa uploads a texture from a pixel buffer object on the GPU: it reads the buffer
as a texel buffer and draws into the texture. On the phone-driver path (Venus to the Android
GPU server, which makes every image linear) that comes out empty: RuneLite's GPU plugin
uploads its whole interface that way every frame, so the game drew with no interface.
The switch sends those uploads down Mesa's plain path (map, copy, upload), the same one the
game's other textures already use. start-runelite.sh sets it only for the phone-driver path.

usage: st-no-blit-transfer.py <mesa source dir>
"""
import re
import sys

path = sys.argv[1] + "/src/mesa/state_tracker/st_context.c"
src = open(path, encoding="utf-8").read()

line = re.compile(
    r"^(?P<indent>[ \t]*)st->prefer_blit_based_texture_transfer = (?P<expr>[^;]+);[ \t]*$", re.M)
m = line.search(src)
if not m or "RD_NO_BLIT_TRANSFER" in src:
    print("!! st-no-blit-transfer: line not found (or already patched) in " + path
          + "; RD_NO_BLIT_TRANSFER will do nothing")
    sys.exit(0)

new = (f"{m.group('indent')}st->prefer_blit_based_texture_transfer = ({m.group('expr')}) &&\n"
       f"{m.group('indent')}   !getenv(\"RD_NO_BLIT_TRANSFER\"); /* RuneDroid: phone-driver path */")
if "<stdlib.h>" not in src:
    src = src.replace("#include", "#include <stdlib.h>\n#include", 1)
    m = line.search(src)
src = src[:m.start()] + new + src[m.end():]
open(path, "w", encoding="utf-8").write(src)
print(">> st-no-blit-transfer: patched " + path)
