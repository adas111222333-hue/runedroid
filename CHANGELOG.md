# What's new

Newest first. Every app update shows the points added here since the version before it.

## 6 December 2026

- Two clients in split screen: a split-screen window counts as landscape but is far too narrow for two RuneLites next to each other, so one couldn't shrink and RuneDroid switched to showing one at a time, which then stuck even after leaving split screen. Now the clients go one above the other when that's the way they fit, and if RuneDroid does have to show one at a time, both come back by themselves when the window changes size (out of split screen, divider moved, rotated).

- Settings → Frame presentation → "Compatible, plain copy": each frame goes to the screen as a copy instead of through memory the game keeps drawing into. Try it if the picture flashes an older frame or lines of garbage for a moment.

## 5 December 2026

- Wiki lookups and other links from RuneLite now open beside the game even when it's full screen: Android starts split screen with the browser next to the game instead of covering it (Settings → Graphics → Screen → Open links beside the game, on by default; Android 12L and newer).
- Quick settings → Beside the game: the OSRS Wiki and up to 6 apps you pick (YouTube, Discord, music…) open next to the game in split screen with one tap, even from full screen. "+ Add app" lists the apps with a home-screen icon; hold an app's tile to take it off. Apps that don't allow split screen open full screen as usual.
- Split screen: optionally slow the game while you use the other app (Settings → Graphics → Screen → Split screen: slow the game…, off by default). RuneLite drops to its background 15 fps while the browser is the app you're using, so the two don't fight over the graphics chip; tapping the game brings full speed back.
- AFK screen by itself: after 1–4 minutes without input (Settings → Game → In the background, or quick settings → AFK screen → By itself; off by default). It only switches the screen to the black AFK screen while the game is the app you're using; it never sends the game anything, and it won't start again until you've touched the game.
- GL threading's description now says to turn it off first if the ground, players or items flicker.

- Split screen / floating window: the game is resized once the window has settled, instead of for every in-between size Android reports while a split opens (each resize made RuneLite redo its layout and the GPU path rebuild its buffers, which could make the picture glitch). The session log now notes every game screen size change.

- Mouse over RuneDroid's own things:
  - The game's cursor no longer stops while the mouse is over an on-screen button (it looked like lag); it keeps following underneath.
  - The phone's pointer shows wherever the game's cursor can't: a hand over the buttons, an arrow over the keyboard and menus, and an arrow outside the game picture (black bars). The mouse no longer vanishes there.
  - Hovering near faded buttons brings them back. The scroll wheel over a menu or the keyboard no longer zooms the game behind it. Clicking a button with the mouse doesn't vibrate the phone.
- Playing with a mouse and no keyboard got better:
  - The on-screen key buttons (Space, the quick-key bar, ⌨, ⇧) stay. Only 🎥, right-click, ↕ and ↻ step aside, since the mouse does those. With a keyboard or controller everything steps aside as before.
  - The mouse's side buttons press keys: button 4 = Space (continue in dialogues), button 5 = Shift held while you hold it (shift-click to drop). Pick any key, right click, the middle button or nothing in Settings → Controls → Mouse or quick settings → Mouse. Each press is one key press. (Button 4 used to right-click.)
  - Lock the mouse to the game, then set its speed (Settings → Mouse, or quick settings → Mouse, which shows up while a mouse is connected). ⚙ frees it for menus; clicking the game locks it again.
  - Reverse the scroll wheel, if zooming feels backwards.

- Game keyboard symbols, like a phone: tap ?123 (next to Fn) for a page with every symbol (! @ # $ % ^ & * ( ) ~ ` _ + [ ] { } \ | ; : ' " < > ?), ABC goes back. Or hold a letter for the small symbol in its corner (same spot as on the ?123 page, so q is ! under the 1); hold / for ?. With hold on, letters type when you let go. Turn it off in the Fn ⚙ menu or Settings → Keyboard → Hold for symbols. The full-width space bar is one key narrower to make room.

- Fixed lag with sound on. The game's sound went through a device that claimed everything was played instantly, so the game's sound code got stuck waiting on the full pipe while holding a lock the game loop needs. RuneDroid now has its own sound device that reports how much sound is really still waiting, so the game never waits on it; with sound off it plays silence at real speed instead of letting the game make sound 30x too fast. Needs the environment update.

## 4 December 2026

- One-finger camera: touching the middle of the screen and holding still for a moment gives a small buzz: drag then and it drags (bank, world map, scroll bars) instead of turning the camera. New ↻ button (move mode → + Add) turns one-finger camera on and off with one tap.
- Quick settings → Game: RuneLite sidebar Show / hide (RuneLite's Ctrl+F11), in case it gets hidden.
- Slide to pick in the right-click menu is off by default: after a long-press, lifting your finger does nothing; tap the option you want. It can still be turned on in Settings → Controls.
- Interface zones: each screen layout keeps its own (portrait, landscape, each split-screen size, render resolution, a keyboard that changes the game's size, one or two clients). Mark a layout once: drag the boxes onto the panels and tap Done, which saves them all for that layout. When a keyboard only draws the game smaller, the zones shrink with it. New Zones button in quick settings; the Zones panel says whether the layout you're in is saved yet.
- Quick settings are regrouped: Sound, Two clients, AFK, Touch (tap or cursor, long-press, one-finger camera, two-finger rotate, pinch, vibration), Buttons and zones, Button layouts, Keyboard, Display, Game.
- New: one-finger camera (touch-to-click mode). A quick drag on the game world turns the camera; drags that start on the inventory, chat, minimap or RuneLite sidebar work as before. To drag something in the middle of the screen (bank items, the world map), hold still a moment first. Settings → Controls → Gestures, or the One-finger camera tile in quick settings.
- Interface zones follow RuneLite's side panel: open or close it and the inventory and minimap zones move with the game, while the sidebar zone shrinks to the icon strip (it follows the panel by itself now, nothing to resize).

## 3 December 2026

- Taps are more forgiving: a finger can move a little more (2 mm, adjustable in Settings → Controls → Tap wiggle room) and still count as a tap or long-press instead of a tiny drag.
- Slide to pick in the right-click menu: after a long-press opens it, keep your finger down, slide to an option and lift to pick it. Lift where you started to pick nothing. Touch-to-click mode; can be turned off in Settings → Controls.
- Two-finger gestures feel steadier: rotate or zoom is decided from what your fingers actually do (moving together = rotate, spreading or closing = zoom), so a rotation no longer turns into a zoom halfway. Pinch zoom always zooms, even if the cursor was over the chat or RuneLite's panel. Fixed the camera jumping when a rotation started.
- New: two-finger rotate can use the arrow keys instead, like the camera stick: drag away from where your fingers started and the camera keeps turning until you come back or let go. It never moves the mouse. Settings → Controls → Gestures, or the Two-finger rotate tile in quick settings (Drag → Arrow keys → Off).
- Camera rotation (two-finger drag or the 🎥 button) always turns the camera, even if your last tap was on the inventory, minimap or RuneLite's side panel. In cursor mode the cursor goes back where you put it afterwards.
- Experimental: phones without a Snapdragon (Mali, Xclipse, PowerVR GPUs) try the phone's own GPU driver instead of slow CPU rendering. It runs the GPU plugin (interface included) on a Snapdragon tablet with Qualcomm's own driver; other GPUs still need testers. On Snapdragon you can try it too: Settings → Graphics → Graphics driver → Phone's own GPU driver. Needs the environment update.
- First Play asks to set RuneLite up for smooth play: GPU plugin with unlocked FPS, and a low frame rate in the background (AFK screen). Also in Settings → Graphics.
- When RuneLite closes by itself, the main screen says why in plain words (out of memory, a Java or graphics crash, Android closing it) and what to try, and a notification tells you if you weren't looking.
- Monitor or TV connected? Play asks which screen to use, and RuneLite's size fits that screen. In desktop mode the game window opens at a useful size.
- Copy / Paste / Cut: tap Fn on the built-in keyboard and C / V / X become them (the phone and the game share the clipboard). Also as key buttons and on the quick-key bar.
- Safer installs: the app only unpacks a Linux environment signed with RuneDroid's own key.
- New app icon: RuneDroid's own dagger.
- RuneDroid has a Discord now: the Discord button on the main screen, or Settings → App → Community.
- Move mode: buttons line up with each other as you drag, Undo, + Add (bring back buttons or add
  a key button for any key), and drop a button on the bin to take it away.
- AFK screen (quick settings ⚙): the game keeps running behind a black screen, or small in the
  middle. Swipe the unlock button to get back (tap the screen or press Back to show it), so a
  stray touch doesn't wake it. It wakes up by itself for RuneLite alerts and before the 5-minute
  AFK logout, and RuneLite runs as a background window meanwhile (fewer frames with FPS Control).
- AFK screen button ☾ on the game screen: tap for black, hold for the game small. Switch it on in
  quick settings → AFK screen, or Settings → Buttons.
- Key buttons: your own on-screen buttons, one key each (Esc, Space, F1…), that you move and
  resize like the others. Settings → Buttons → Key buttons. Holding one holds the key.
- Screenshots to the gallery now also picks up the second client's, and one taken in the last
  seconds before you stop the game.
- Battery and temperature corner, switched on in quick settings.
- Quick settings: a "Screen turns" tile for auto / landscape / portrait.
- Android sees RuneDroid as a game: game boosters and Game Dashboard work with it, and Android's
  battery game mode lowers the resolution.

## 2 December 2026

- Two clients: pick side by side or one above the other for landscape and for portrait
  (Settings → Game → Two clients, or the Layout tile in quick settings). Landscape is side by
  side by default.
- Two clients: new setting "Leave room for the second client" (Settings → Game). On, as before:
  opening the second one later just works. Off: playing just one gets the full-size interface.
- Resize each on-screen button on its own: in move mode, hold a button and pinch with a second
  finger anywhere. Double-tap a button for its normal size. Saved per orientation and in layouts.
- Gyro aiming for controllers: turn the phone to move the cursor, while holding a button (R2 by
  default) or always. Settings → Controls → Controller and pen. Controllers with their own
  gyroscope (like PlayStation ones) are used when Android allows it.
- A one-time warning about the account risk when you first open the app.
- Split screen: wiki and other links from RuneLite open in your browser on the other half, and the
  game stays where it is (it no longer drops into picture-in-picture and ends the split).
- Every update now tells you what's new, on the update banner and the first time you open the
  new version.
- No more black band above the Android keyboard.
- Hold Fn on the built-in keyboard for its menu: keyboard style, resize, dark keys, key pop-up,
  move buttons and all keyboard settings.
- Settings opened from inside the game take you back to the game when you close them.
- Back closes whatever panel is open first, then opens or closes the keyboard.
- RuneLite still fits on screen while a keyboard is open.
- Shift, R and buttons you're holding stay bright when the others fade.
- The zones list in move mode is now an in-game panel too.
- A controller lets go of held buttons when you leave the game.
