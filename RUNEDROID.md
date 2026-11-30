# RuneDroid

RuneLite on Android, with real GPU rendering. Built on top of [Termux:X11](https://github.com/termux/termux-x11).

```
RuneDroid app
 ├─ Launcher / Settings / in-game 🖱/👆 button          (runedroid/)
 └─ GameService
     └─ app_process → Termux:X11 X server (lorie/)  ──► the game window you see
         └─ proot → Debian arm64                    (rootfs/, downloaded on first launch)
             └─ start-runelite.sh
                 ├─ Mesa Turnip (Vulkan on your Adreno via /dev/kgsl-3d0)
                 ├─ Zink (OpenGL 4.6 on top of that → RuneLite GPU plugin works)
                 └─ java -jar RuneLite.jar
```

Why it should beat Droideck: in a normal Linux-on-Android desktop, everything is drawn by the
CPU (llvmpipe). Here OpenGL runs on the actual GPU, the X server draws straight to an Android
surface, and there's no desktop environment eating resources.

---

## 1. One-time setup (GitHub builds everything for you)

You need a GitHub account and git on your laptop.

1. Create an **empty** repo on GitHub, e.g. `runedroid` (public = free Actions minutes incl. the arm64 runner).
2. On the laptop:

   ```bash
   git clone https://github.com/termux/termux-x11 runedroid
   cd runedroid
   git checkout 24ce2076fe68eff1599da286c5c162f7693c0501
   git checkout -b runedroid
   git am /path/to/runedroid.patch
   git remote set-url origin https://github.com/<you>/runedroid.git
   git push -u origin runedroid
   ```

3. Go to the repo's **Actions** tab. The push starts two jobs:
   - **Build APK** (~15–25 min first time, it compiles the X server)
   - **Build Linux environment** (~20–40 min, it compiles Mesa on GitHub's arm64 machine)

   When both are green you'll have two releases: `apk-latest` and `rootfs-latest`.
   The APK already knows to download the environment from *your* repo.

Later changes: push again and the APK rebuilds. The environment only rebuilds when you
touch `rootfs/`, or when you run the workflow by hand with **"Also rebuild the Linux environment"**
ticked (do that now and then to pick up new Mesa versions).

## 2. On the phone

1. Install `runedroid-release.apk` from the `apk-latest` release.
2. Open RuneDroid → **Install & play**. Downloads ~200 MB and unpacks it (a minute or two).
3. Hit **Play**. The first start takes a while: the RuneLite launcher downloads the client.

Updates: the main screen shows the app version (`v0.1.<build>`) and the environment date, checks
GitHub by itself and has a **Check for updates** button. A newer APK or environment shows up as a
bar with an **Update** button; your RuneLite settings and login are kept.

## 3. Logging in

- **Old-style (non-Jagex) account:** just log in inside the game.
- **Jagex Account:** RuneLite normally gets its login from the Jagex Launcher, which doesn't
  exist on Android. Same trick Linux players use:
  1. On your PC, open RuneLite's launcher settings (*RuneLite (configure)* on Windows, or the
     launcher's client-arguments option) and add `--insecure-write-credentials`.
  2. Start RuneLite once **through the Jagex Launcher**. It writes
     `~/.runelite/credentials.properties` (Windows: `%USERPROFILE%\.runelite\`).
  3. Copy that file to the phone → RuneDroid **Settings → Import credentials.properties**.
  4. Remove the argument on the PC again if you like.

  That file *is* your login session, so don't share it. "Remove saved login" in settings deletes it.

## 4. Getting 60+ fps

1. In RuneLite: enable the **GPU** plugin (or 117 HD). In its settings turn on **Unlock FPS** and set
   the **FPS target** to 60 (or 120, both screens can do it).
2. Check the log on the main screen. Near the top it prints which OpenGL you got:
   - `zink Vulkan … Adreno … (MESA_TURNIP)` → GPU is working 👍
   - `llvmpipe` → it fell back to the CPU; the lines above it say why
3. If it works but feels slow: **Settings → Frame presentation → Direct**. If that gives a black or
   frozen screen, switch back to Compatible.
4. **Render resolution** (landscape / portrait) is how many pixels the game draws: lower is faster
   and makes everything bigger. It goes sharper by itself whenever RuneLite wouldn't fit (portrait,
   split screen, keyboard open).
5. **RuneLite UI scale** makes text and panels bigger and sharp (costs some GPU). Portrait has less
   room: on a 2400×1504 tablet RuneLite (game + side panel) fits up to about 1.4×, so a bigger
   setting is used as "as big as fits" there.
6. **Java memory**: 1 GB is enough for plain RuneLite; give 117 HD or lots of plugins 2–4 GB. Only
   sizes your device has RAM for are offered.

## 5. Controls

- **🖱 mouse cursor mode:** drag like a laptop trackpad, tap = left click, long-press = hold the left
  button (drag items), **second-finger tap = right click** (rest one finger, tap with another).
- **👆 tap to click mode:** the click happens right where you tap, long-press = right click.
- **R**: arm it, the next tap is a right click. **⇧**: latches Shift (shift-click drop).
- **Two fingers**: drag = rotate the camera, pinch = zoom (it's the mouse wheel, so pinching over a
  list scrolls it).
- **🎥** hold = middle mouse button: drag off it, or keep holding it and drag another finger.
- **↕** (optional, Settings): hold and drag to scroll the bank, RuneLite's side panel, chat.
- **Arrow keys** (optional): hold to rotate. Another finger can keep clicking the game meanwhile.
- **Quick-key bar** at the top: any keys you list in Settings (Esc, Space, 1–5, F-keys…).
- **⌨**: Android keyboard, or the built-in game keyboard (Settings → Keyboard) with arrows, Tab,
  punctuation and **Fn** for F1–F12. In split screen / floating windows the Android keyboard is used.
- **Long-press 🖱** for the menu: back to launcher, keyboard, arrows, **Move buttons**, settings, stop.
  Buttons can also be moved from Settings → Move buttons. Portrait and landscape each keep their
  own layout.
- **Links** in RuneLite (wiki lookups, plugin pages, the RuneLite account login for settings sync)
  open in your Android browser.
- RuneLite alerts become Android notifications; RuneLite screenshots go to Pictures/RuneDroid.
- **Battery saver** (on by default): when the game leaves the screen (home, another app, screen
  off; not picture-in-picture), RuneLite is told it lost focus, like an unfocused window on a PC.
  In RuneLite turn on the **FPS Control** plugin → **Limit FPS Unfocused** and set the unfocused
  target low (5–10): it then barely draws while you're away. It's back to full speed the moment
  you return.
- **Settings → RuneLite settings**: back up your RuneLite profiles and plugin settings to a zip,
  and restore them. Restore also takes a zip of your PC's `.runelite` folder (its `profiles2`
  folder is enough) to bring your desktop setup over. Your login isn't put in backups.
- Split screen, floating windows and picture-in-picture (Settings → Display) work.
- Everything else from Termux:X11 (pointer capture for a real mouse, gestures…) is under
  **Settings → Display & input (advanced)**. A Bluetooth mouse/keyboard works too.

## 6. Troubleshooting

| What you see | Try |
|---|---|
| Black screen, log stops after "Launching RuneLite" | Wait, since the first start downloads the client. Still nothing: Settings → Legacy drawing |
| Black screen with GPU on | Frame presentation → Compatible, or Graphics driver → CPU to confirm the rest works |
| `/dev/kgsl-3d0 not found` | Device isn't an Adreno/Snapdragon one, so the GPU path can't work |
| "Download failed: HTTP 404" | The `rootfs-latest` release isn't built yet (check Actions) |
| Crashes / out of memory | Settings → Java memory 2 GB or more |
| Game window says "Not connected" | Stop → Play, then Share log and send it |
| Something broke in the environment | Settings → Reinstall environment |
| Need more detail | Settings → Verbose log, reproduce, then **Share log** on the main screen |

Mesa / Turnip knobs (e.g. `TU_DEBUG=…`, `ZINK_DEBUG=…`, `MESA_VK_WSI_PRESENT_MODE=immediate`) go into
**Settings → Extra environment variables**, one per line.

## 7. Building locally instead of on GitHub

- APK: Android SDK + the NDK version from `lorie/version.gradle`, then
  `git submodule update --init --recursive && scripts/fetch-proot.sh && ./gradlew :runedroid:assembleRelease`
  (pass `-PrunedroidRootfsUrl=https://…/rootfs-arm64.tar.xz` to bake in a download URL).
- Environment: `rootfs/build-rootfs.sh` with Docker. On an x86 PC, enable arm64 emulation first
  (`docker run --privileged --rm tonistiigi/binfmt --install arm64`). It works, just slowly.

## Notes

- License: GPL-3.0, inherited from Termux:X11. RuneLite is BSD-2; the game client itself is
  downloaded at runtime and never bundled.
- This is an unofficial way to run an approved client. It's meant for personal sideloading. Jagex
  only blesses RuneLite on desktop, so don't publish it as "RuneLite for Android".
