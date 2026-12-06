<p align="center"><img src="docs/banner.png" alt="RuneDroid: unmodified RuneLite on Android"></p>

[![Latest version](https://img.shields.io/github/v/release/adas111222333-hue/runedroid?label=latest)](../../releases/latest)
[![Downloads](https://img.shields.io/github/downloads/adas111222333-hue/runedroid/total)](../../releases)
[![Discord](https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white)](https://discord.gg/CnfX3Uvjxz)

Questions, bugs or ideas? Come to the **[RuneDroid Discord](https://discord.gg/CnfX3Uvjxz)**.

## ⚠️ Use at your own risk

RuneDroid is **unofficial**. It isn't made, endorsed or supported by Jagex or RuneLite. By using
it you accept these risks:

- **Your account can get banned.** Jagex only approves certain clients, and running RuneLite this
  way isn't one of them. The r/osrs moderators consider apps like this not allowed by Jagex, and
  players have reported bans from similar RuneLite-on-phone projects. Touch input may also look
  different from a normal mouse. **Only use an account you can afford to lose.**
- **Installing an APK from outside the Play Store.** Only install it from this repo's releases.
  Each release lists its signing fingerprint
  (`70c0fccf30cfec2db600857cec4b4cf1c8b483bfbbfdfad51754a991cb46da9a`); an APK from anywhere else
  could be a fake that steals your login. Google Play Protect warns about this app because it
  targets an older Android version (the Linux environment needs that); that warning is expected.
- **It's experimental.** It can break after Android, RuneLite or game updates, and you could lose
  settings. Use **Settings → Back up settings** now and then.
- **Your device.** High frame rates heat the phone up and use a lot of battery.
- **No official support.** Don't report RuneDroid problems to Jagex or RuneLite; open an issue
  here instead.
- **You're responsible for your own account.** I'm not responsible for any bans, lost accounts or
  anything else that happens to yours.

**I can't see any of your information.** RuneDroid has no servers, accounts, analytics or crash
reporting. Your password only goes into Jagex's own page in your browser, and your login stays on
your device. Nothing is sent to me or anyone else.

Every input is one physical action from you: one tap = one click, one key press = one key. There
are no macros, auto-repeat, timers or screen reading, and there won't be.

RuneScape and Old School RuneScape are trademarks of Jagex Ltd; RuneLite is a trademark of its
developers. Please don't call this "RuneLite for Android".

## Quick start

<a href="../../releases/latest/download/runedroid-release.apk"><img src="https://img.shields.io/badge/Download-APK-7A2A1A?style=for-the-badge&logo=android&logoColor=white" alt="Download the APK" height="48"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.runedroid%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fadas111222333-hue%2Frunedroid%22%2C%22author%22%3A%22Smuk%22%2C%22name%22%3A%22RuneDroid%22%7D"><img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48"></a>

1. Install the APK (allow your browser to install apps when it asks). Or add it to
   [Obtainium](https://github.com/ImranR98/Obtainium), which installs and updates apps straight
   from GitHub. RuneDroid also finds its own updates.
2. Open RuneDroid → **Install & play**. It downloads the Linux environment (~200 MB) once.
3. **Log in with Jagex Account**, then tap **Play**.

Needs Android 8+ on 64-bit ARM, best on Snapdragon. More: [Install](#install),
[Logging in](#logging-in), [Controls](#controls), [Troubleshooting](#troubleshooting).

## What it is

Play Old School RuneScape with the official, unmodified **RuneLite** on Android, with real GPU
rendering (the GPU plugin and 117 HD, with high frame rates on Snapdragon phones and tablets), a
touch-friendly overlay, a built-in game keyboard and portrait mode.

## Screenshots

![Playing on a tablet, with the on-screen buttons](docs/screenshots/tablet-buttons.jpg)

![Two clients side by side](docs/screenshots/two-clients-side-by-side.jpg)

![RuneLite's Quest Helper panel next to the game](docs/screenshots/tablet-quest-helper.jpg)

<p align="center">
  <img src="docs/screenshots/two-clients-stacked.jpg" width="32%" alt="Two clients stacked on a phone">
  <img src="docs/screenshots/main-screen.jpg" width="32%" alt="The main screen">
  <img src="docs/screenshots/whos-playing.jpg" width="32%" alt="Picking who plays">
</p>
<p align="center">
  <img src="docs/screenshots/quick-settings.jpg" width="32%" alt="Quick settings">
  <img src="docs/screenshots/quick-settings-more.jpg" width="32%" alt="More quick settings">
  <img src="docs/screenshots/settings-buttons.jpg" width="32%" alt="Settings">
</p>

## How it works

```
RuneDroid app
 ├─ Launcher, Settings, the in-game overlay           (runedroid/)
 └─ GameService
     └─ Termux:X11 X server (lorie/)  ──► the game window you see
         └─ proot → Debian arm64                       (rootfs/, downloaded on first launch)
             └─ start-runelite.sh
                 ├─ Mesa Turnip: Vulkan on your Adreno GPU
                 ├─ Zink: OpenGL on top of it, so RuneLite's GPU plugin and 117 HD work
                 └─ java -jar RuneLite.jar             (official launcher, downloads the client)
```

There's no emulation: Android already runs a Linux kernel, and everything (Java, RuneLite, the
graphics driver) is native ARM64 code. RuneLite sees an ordinary Linux PC with a screen, a mouse
and a keyboard; your touches arrive as normal mouse clicks and key presses.

## Requirements

- Android 8 or newer, 64-bit ARM (arm64).
- **Best on Snapdragon (Adreno GPU).** That's all it has been tested on. Other phones (Exynos,
  Tensor, MediaTek, with Mali, Xclipse or PowerVR GPUs) now try the phone's own GPU driver
  through a small GPU server (Venus), **experimental**: it runs the GPU plugin on a Snapdragon
  tablet with Qualcomm's own driver, but hasn't been tried on those GPUs yet. If that doesn't work
  they fall back to CPU rendering, which works but is slow. Got one of those phones? Tell us on
  the [Discord](https://discord.gg/CnfX3Uvjxz) whether it works, with your log (Share log).
- About 1.5 GB free space; 6 GB+ RAM recommended for 117 HD.

## Install

1. Download `runedroid-release.apk` from the [Latest release](../../releases/latest) and install
   it (allow installing apps from your browser when asked).
2. Open RuneDroid → **Install & play**. It downloads the Linux environment (~200 MB) once.
3. Tap **Play**. The first start takes a little longer while RuneLite downloads the game client.

The main screen shows the app and environment versions and checks for updates by itself (or tap
**Check for updates**). Updates keep your settings and login. What changed in each version is in
[CHANGELOG.md](CHANGELOG.md), on each release, and in the app after updating.

## Logging in

- **Jagex Account:** tap **Log in with Jagex Account** on the main screen. Jagex's own login page
  opens in your browser (with 2FA); afterwards you pick your character and you're back in the app.
  Your password only ever goes into Jagex's page. Tap the account line again to switch characters
  or when the game says "Failed to login" (the saved session has expired).
- **Or** import a `credentials.properties` from desktop RuneLite (Settings → Import), written by
  RuneLite started from the Jagex Launcher with `--insecure-write-credentials`.
- Old non-Jagex accounts just log in inside the game.

The saved login stays in the app's private storage. It's never included in backups or shared logs.

## Getting high fps

1. In RuneLite, turn on the **GPU** plugin (or **117 HD**), enable **Unlock FPS** and set the
   **FPS target** (your screen's refresh rate, or higher). Your phone's performance mode helps too.
2. The log on the main screen should show `zink Vulkan … Adreno … (MESA_TURNIP)`. If it says
   `llvmpipe`, it fell back to the CPU; the lines above say why.
3. **Settings → Render resolution**: lower is faster and makes everything bigger. Portrait and
   landscape each have their own.
4. **Settings → RuneLite UI scale**: bigger, sharp text and panels.
5. **Settings → Java memory**: 1 GB is enough for plain RuneLite; give 117 HD or lots of plugins
   2–4 GB.
6. **Settings → GL threading** (experimental): can add fps when the CPU is the limit (117 HD);
   compare on and off. **Steady performance** trades a little top speed for fewer heat drops.
7. **Settings → Faster startup** (on by default): one Java process instead of two, plus a class
   cache, so starts are quicker after the first one.

## Controls

- **How to play:** the first game start shows the controls on one card; quick settings →
  How to play shows it again.
- **⚙ Quick settings:** tap ⚙ (or long-press the mode button) while playing: battery and
  temperature, sound on/off (or whose sound with two clients) and game volume, the AFK screen,
  apps beside the game, touch mode, long-press right click, camera style, pinch and rotate,
  vibration, mouse (when one is connected), hide / move / resize / fade the buttons, interface
  zones, button layouts, keyboard, sharpness, battery mode, steady performance, RuneLite's
  sidebar, and the way out to the full settings, main screen or stop. Changes apply right away.
- **🖱 Mouse cursor mode:** drag like a trackpad, tap = left click, long-press = hold (drag items),
  **tap a second finger = right click**.
- **👆 Tap to click mode:** clicks right where you tap, long-press = right click. Tap the mode
  button to switch.
- **Two fingers:** drag = rotate the camera (smooth, or arrow keys like a joystick), pinch = zoom.
- **One-finger camera** (tap mode, optional): a quick drag on the game world turns the camera.
  Hold still a moment (it buzzes) to drag items or the world map instead; ↻ turns it on and off.
- **R:** the next tap is a right click. **⇧:** holds Shift (shift-click drop).
- **Camera button:** 🎥 (middle mouse drag) or a **joystick** that holds the arrow keys, with an
  adjustable dead zone in the middle.
- **↕:** hold and drag to scroll the bank, RuneLite's side panel or chat.
- **Quick-key bar:** any keys you list in Settings (Esc, Space, 1–5, F-keys…).
- **⌨ Game keyboard** (Settings → Keyboard): chunky keys, phone-style Shift (tap = one capital,
  double-tap = caps lock), key preview, brown or dark colours. **Hold Fn ⚙** for its menu: full
  width, split, one-handed or floating style, resize / move it, move the on-screen buttons, and
  keyboard settings. Tap Fn for F1–F12. Symbols like a phone: tap **?123** for the symbol page,
  or hold a letter for the symbol shown in its corner.
- **Interface zones:** ⚙ → Zones: mark the inventory, minimap and chat once for each screen
  layout (portrait, landscape, each split-screen size, keyboard open); RuneLite's sidebar zone
  follows the sidebar by itself. In tap mode an up-down drag in the chat or sidebar scrolls it
  like a phone list, and drags starting on the panels never turn the camera.
- **Two clients:** Settings → Two clients, then log a second character in from the main screen.
  Play then asks who's playing: either character, or both side by side (landscape) or one above
  the other (portrait). Quick settings opens or closes each one while you play, swaps them, shows
  only the one you're using, and picks whose sound you hear (the one you're using, either one,
  both, or none). In tap-to-click mode the first touch on the other client only picks it (a
  yellow frame shows which one you're on), so you never click by accident. Multi-logging is
  allowed by Jagex as long as the accounts don't work together to exploit the game.
- **Move buttons:** ⚙ → On-screen buttons: Move them. Portrait and landscape keep their own
  layouts. Buttons dim after a few seconds untouched and come back when you touch near them.
- **Button layouts:** three saved sets of buttons (which ones, size, positions), e.g. one for
  skilling and one for bossing; switch in quick settings, hold one to rename it.
- **Game controller:** left stick = cursor, A = left click, B = right click, right stick or D-pad
  = camera, L1/R1 = zoom, press the left stick = middle mouse, Start = quick settings, Select =
  keyboard; X, Y, L2, R2 and R3 are yours to set (Settings → Controls). One press = one input.
- **Pen / stylus:** hover moves the cursor, touching clicks, the pen's button right-clicks.
- **A real mouse or keyboard** works as-is. With a keyboard or controller connected the on-screen
  buttons step aside; with just a mouse, only the ones it replaces do (key buttons stay). The
  mouse's side buttons press keys (Space and held Shift by default, any key in Settings → Mouse),
  and the mouse can be locked to the game with its own speed.
- **☾ AFK screen:** the game keeps running behind a black screen (or small in the middle) to save
  battery. It lights up and buzzes on RuneLite alerts (Idle Notifier) and, optionally, before
  the 5-minute logout; any tap brings it back. It can also start by itself after 1–4 minutes
  without input. It never sends anything to the game.
- **Beside the game:** quick settings opens the OSRS Wiki or up to six apps you pick (YouTube,
  Discord, music…) next to the game in split screen with one tap, even from full screen.
- **Shortcuts:** long-press the RuneDroid icon for Play (or Play each character / both).
- **If RuneLite closes by itself**, the main screen offers to reopen it (with two clients, a
  banner in the game reopens the one that closed).
- **Battery mode:** at 20% battery and below (not charging) the resolution drops to 40% until
  you charge; you get a heads-up if the device gets hot.

## Also

- RuneLite links (wiki lookups, plugin pages) open in your browser beside the game (split
  screen), or over it if you turn that off.
- RuneLite notifications become Android notifications; screenshots go to Pictures/RuneDroid.
- **Battery saver:** when the game is off screen, RuneLite is told it lost focus. With RuneLite's
  **FPS Control** plugin set to limit unfocused FPS, it barely draws while you're away.
- **Settings → Backup / restore:** RuneLite profiles and plugin settings plus RuneDroid's own
  settings (buttons, keyboard, zones…) in one zip. Restore also accepts a zip of your PC's
  `.runelite` folder.
- Split screen, floating windows and picture-in-picture work. In split screen the game can drop
  to 15 fps while you use the other app (Settings → Graphics → Screen), so a page loading in the
  browser doesn't make it stutter.

## Privacy

RuneDroid has no accounts, ads, analytics or crash reporting, and sends nothing anywhere: the
developer never sees your password, login, characters or anything else. It only
connects to GitHub (updates and the environment download), Jagex (login) and whatever RuneLite
itself connects to. The log stays on the phone until you tap **Share log**; shared logs have login
secrets and your character name blanked out.

## Troubleshooting

| What you see | Try |
|---|---|
| Black screen, log stops after "Launching RuneLite" | Wait: the first start downloads the client. Still nothing: Settings → Legacy drawing |
| Black screen with the GPU on | Settings → Frame presentation → Compatible |
| `/dev/kgsl-3d0 not found` | Not a Snapdragon device, so only CPU rendering works for now (testers wanted) |
| Game says "Failed to login" | Log in again (main screen → Jagex Account) |
| Crashes / out of memory | Settings → Java memory 2 GB or more |
| Something broke in the environment | Settings → Reinstall environment |
| Need more detail | Settings → Verbose log, reproduce, then **Share log** |

Mesa knobs (`TU_DEBUG=…`, `ZINK_DEBUG=…`) go into Settings → Extra environment variables.

## Building it yourself

Don't want to trust a stranger's APK? Build your own from this code, on GitHub's servers, in
about 20 minutes. No computer needed, a phone browser works:

1. **Fork** this repo (top right), then open your fork's **Actions** tab and enable workflows.
2. **Actions → RuneDroid → Run workflow** on the `runedroid` branch. The first run also builds
   the Linux environment, since your fork doesn't have one yet (the newest Mesa, about an hour).
3. Install `runedroid-release.apk` from your fork's **Releases**. Your copy downloads the
   environment from your fork too.

Without your own signing key the build uses a throwaway one that changes every run, so each new
build only installs after uninstalling the last (which also logs you out). Add your own key (see
[Signing](#signing)) and your builds update each other like normal. Your builds can't update
over the official app, or the other way round: Android only installs updates signed with the
same key.

What the two jobs do:

- **Build APK** compiles the app (about 15 minutes) and publishes it as its own release
  (`v0.1.<run number>`, marked Latest, so each version keeps its download count). It also updates
  `apk-latest`, where versions before 0.1.82 look for updates.
- **Build Linux environment** builds the Debian arm64 environment with the newest Mesa (on GitHub's
  arm64 runner) and publishes `rootfs-latest`, signed with your key if you set one up. It reruns
  when `rootfs/` changes, or by hand. Its notes carry the earlier download count over, since
  replacing the files resets it.

Locally: Android SDK + the NDK from `lorie/version.gradle`, then
`git submodule update --init --recursive && scripts/fetch-proot.sh && ./gradlew :runedroid:assembleRelease`.
The environment builds with `rootfs/build-rootfs.sh` (Docker, arm64).

## Signing

Release APKs are signed with a private key that is never in the repo. GitHub Actions takes it from
two repository secrets (Settings → Secrets and variables → Actions):

- `RUNEDROID_KEYSTORE_B64`: the keystore file, base64-encoded
- `RUNEDROID_KEYSTORE_PASSWORD`: its password (the key alias is `runedroid`)

Each release lists the signing certificate's SHA-256 fingerprint, so you can check an APK came
from this repo. In a fork, make your own key, for example:

```
keytool -genkeypair -keystore release.jks -storetype PKCS12 -alias runedroid \
  -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=RuneDroid"
base64 -w0 release.jks   # paste the output into RUNEDROID_KEYSTORE_B64
```

Keep the keystore and password safe: without them, new builds can't update the installed app.

The Linux environment is signed with the same key: each environment release carries
`rootfs-arm64.tar.zst.sig`, and the app refuses to unpack an environment from its built-in link
unless that signature matches the key the app itself is signed with. So even a copy of the
environment served from somewhere else (say, a repo that took over an old GitHub name) is never
run. A link you type into Settings → Environment URL yourself isn't checked.

## Credits and licenses

RuneDroid is licensed under the **GPL-3.0** (see `LICENSE`). It builds on:

- [Termux:X11](https://github.com/termux/termux-x11): the X server and input handling (GPL-3.0).
  Its original README is in `docs/README-termux-x11.md`.
- [PRoot](https://github.com/proot-me/proot), Termux's build (GPL-2.0).
- [Debian](https://www.debian.org), [OpenJDK](https://openjdk.org) 21 (GPL-2.0 with Classpath
  exception), [Mesa](https://mesa3d.org) Turnip and Zink (MIT),
  [matchbox-window-manager](https://www.yoctoproject.org) (GPL-2.0).
- [RuneLite](https://github.com/runelite/runelite) (BSD-2-Clause): downloaded at runtime by its own
  launcher, never bundled or modified.
- Fonts: [Pixelify Sans](https://github.com/eifetx/Pixelify-Sans) and
  [Silkscreen](https://kottke.org/plus/type/silkscreen/) (SIL Open Font License 1.1, see
  `runedroid/FONT-LICENSE-*.txt`).
- The Old School look is drawn from scratch; no Jagex artwork or fonts are included.
