# Mango OS: an iOS-style Home Screen + Lock Screen for the Galaxy A56

Mango OS is an Android launcher app (an APK) with a "liquid glass" look inspired by iOS. It doesn't
modify One UI, so you can switch between Mango OS and One UI Home whenever you want.

## Install

1. Download `MangoOS.apk` on the phone:
   https://github.com/waza676767-commits/cobra-launcher/raw/claude/samsung-a56-custom-os-at7kcn/android/apk/MangoOS.apk
2. If Samsung blocks the install, it's **Auto Blocker**: Settings › Security and privacy ›
   Auto Blocker → off, install, then turn it back on. If Google Play Protect asks, tap
   **More details › Install anyway**. Both appear for any APK that isn't from an app store.
3. Open **Mango OS** from the app drawer. A short setup screen lists three switches: **Home Screen**,
   **Notifications** and **Dynamic Island**. Each is optional, and each gets a green tick once it's on.
   If Android says "Restricted setting", the screen shows the four taps that fix it
   (App info › ⋮ › Allow restricted settings). You only do that once.

Updating from 1.3: just install the new APK over it, no need to uninstall.

If you had the earlier test version (**Aura**), uninstall it: Mango OS is a separate app.

**Mathy** (optional companion app, blue book icon):
https://github.com/waza676767-commits/cobra-launcher/raw/claude/samsung-a56-custom-os-at7kcn/android/apk/Mathy.apk

A newer APK only installs over the old one if both are signed with the same key. Keep
`mango.jks` and its password private (they're never committed). To make GitHub builds use the key,
add the secrets `MANGO_KEYSTORE_B64` (`base64 -w0 mango.jks`) and `MANGO_KEY_PASSWORD`. Without them,
the workflow signs with a temporary debug key, and you'd have to uninstall before installing that build.

## What's new in 1.5

- **Real Liquid Glass.** Glass is no longer just blurred. Every panel, icon, widget and button is a
  slab of glass with a rounded bevel that bends the wallpaper behind it, like a lens: things passing
  under an edge curve and stretch, and sharp edges pick up a faint rainbow fringe. The blur is light,
  so you see through it. A dark hairline outlines each piece and a bright one catches the light at the
  top-left and bottom-right. It's a GPU shader (Android 13+); older Android gets plain frosted glass.
- **Liquid touch.** Press a glass button, the Search pill or a lock screen button and it swells a
  little, lights up under your finger and turns into a magnifying lens. Let go and it wobbles back
  like a drop of liquid. App icons and widgets sink a little and glow where you touch them.
- **New motion.** Opening an app zooms the Home Screen into its icon; coming back settles out of it.
  After you unlock, icons and widgets fly in from the middle outwards and land with a soft bounce.
- **Liquid wallpaper** (new default): Obsidian in Dark mode and Pearl in Light mode, switching by
  itself. Both are soft monochrome glass pebbles lit from the top-left. If you were on the old blue
  Lagoon default, 1.5 switches you to Liquid once. Pick anything else in Settings › Wallpaper.
- **Light mode, properly.** Settings › Appearance › Light (or Automatic). Clear icons get graphite
  glyphs on milky glass, widget text turns dark, labels and page dots turn dark over a light
  wallpaper, and the lock screen clock, date and widgets turn dark when the wallpaper behind them is
  light.
- **Dynamic Island.** A second activity buds off the island like a drop of ink and merges back the
  same way. Opening it springs out with the content growing into place (no more squeezed layouts
  mid-animation). Songs without artwork get a grey tile like Apple Music. A paused song leaves the
  island a few seconds after you pause it (before, it could stay for good), and the compact pill is
  narrower, so it covers fewer of One UI's notification icons.
- **Fixes.** The lock screen padlock no longer overlaps the date. Wallpaper previews in Settings were
  drawn dimmed; album art on the lock screen could turn see-through after a song without artwork;
  the selection ring around a wallpaper was cut off; "1 steps left".
- New installs start with Clear icons.

## What's new in 1.4

- **Fewer permissions.** Mango asks for only two: Internet (weather) and Set wallpaper. Location,
  "delete apps" and wallpaper-size permissions are gone. Weather finds your city from the phone's
  time zone instead of GPS, or you pick one.
- **First-run setup** with a checklist and plain steps for Android's "Restricted setting" block.
  You never need to turn off antivirus or Play Protect for Mango to work, only Auto Blocker while
  installing the APK (turn it back on right after).
- **Liquid Glass.** Glass surfaces now bend the wallpaper at their edges like a lens, with a faint
  colour split and a thin light rim that's brightest where the edge faces the light. Drawn by a GPU
  shader, so it costs nothing on the CPU. Text-heavy glass (widgets, notifications, menus) keeps a
  stronger blur so it stays readable.
- **No gradients.** Icon sheen, the weather widget's sky, the lock screen clock and the lock screen
  shading are flat now.
- **Snappier.** Every spring and fade is about 18% quicker at the default speed.

## Permissions

| What | Why | How |
|---|---|---|
| Internet | Weather | Granted at install |
| Set wallpaper | Use the Mango wallpaper as the phone's | Granted at install |
| Notification Access | Lock screen, badges, music, Dynamic Island calls and messages | Optional switch in setup |
| Accessibility (Dynamic Island) | Drawing around the camera | Optional switch in setup |
| Default Home app | Being your Home Screen | Optional, Android's own sheet |

## Switching between Mango OS and One UI Home

- **Mango Settings → Switch Home Screen** opens Android's default home app list.
- **Quick Settings tile:** pull down the panel, tap ✎ (edit) and drag **Switch Home** in. One tap
  then takes you to the picker.
- If you're on One UI Home, open **Mango OS** from the drawer to use it without changing anything.

## What's in it

**Home screen**
- iPhone-style pages, with the **App Library** after the last page: a search bar and every app
  sorted into groups (Suggestions, Recently Added, Social, Entertainment, Productivity…).
- 4×6 grid sized for the A56's tall 20:9 screen. You can change it to 5 columns or 5/7 rows.
- Glass dock (4 or 5 apps) and a **Search** pill that turns into page dots while you swipe.
- Long-press an icon for its menu (app shortcuts, App Info, Hide, Uninstall). Long-press and
  drag to rearrange: icons slide out of the way. Drop one icon on another to make a folder.
  Hold at the screen edge to move to another page.
- Long-press empty space to enter edit mode: **+** adds widgets, ⚙ opens settings,
  **Done** finishes.
- Swipe down anywhere to search apps.
- Four icon looks: **Colourful**, **Dark**, **Clear** (frosted glass) and **Tinted**.
- Notification badges on icons (number or dot).

**Custom icons & names (Mathy)**: open Mathy, pick any app, give it a new name and a new icon:
a ready-made look (Math, Calculator, Notes, Geometry…), an emoji or letters on a colour, a photo,
or another app's icon. Mango OS picks it up instantly everywhere: Home Screen, dock, folders,
App Library, Search (it finds the new name, not the old one) and lock screen notifications.
Shortcut: long-press an app in Mango OS › **Change Icon & Name**. **Reset to Original** in Mathy
undoes it. Uninstalling Mathy puts every app back to normal. Android only lets the home screen app
show custom icons, so the changes appear in Mango OS, not in One UI Home.

**Widgets**: Weather, Clock (analog / digital), Calendar (day / month) and Batteries in small,
medium and large sizes. You can also add normal Android widgets from any app.

**Lock screen**: a big glass clock with the date, small widgets (battery, weather, alarm, date),
your notifications as glass cards (swipe sideways to clear, tap a stack to expand), music
controls, a flashlight button and a camera button.

**Dynamic Island** (new in 1.3): a black pill around the front camera that morphs like the
iPhone's, with a bouncy spring.
- **Live activities**: phone and WhatsApp-style calls (incoming call with Answer / Decline, then a
  call timer), music (artwork, a waveform in the song's colour, progress, play / pause / skip),
  timers, stopwatch and ringing alarms, Maps navigation, downloads and Quick Share (progress ring),
  screen and voice recording, and the flashlight.
- **Alerts**: new messages drop out of the island (sender, two lines of the message, tap to open),
  plus Silent / Vibrate / Ring, Do Not Disturb (Modes and Routines), Power saving, Airplane mode,
  Charging with battery level, Low battery, headphones / earbuds connecting, and a padlock when you
  unlock.
- **Gestures** like iOS: tap to open the app; touch and hold (or pull down) to expand; swipe
  sideways to tuck an activity away; tap outside to close it. With two activities at once, the
  second becomes a small bubble next to the island.
- **Move and resize it**: Settings › Dynamic Island › *Move on Screen* (drag it, tap to finish),
  or the Width / Height / Left–Right / Up–Down sliders. Each kind of activity has its own switch.
- The app you're in doesn't show its own activity twice, and the island hides in landscape
  (videos, games), except for incoming calls.

Turning it on: Settings › Dynamic Island › **Turn On Dynamic Island** opens Android's Accessibility
settings. Pick **Mango Dynamic Island** and turn it on. An accessibility service is the only way an
app is allowed to draw around the camera, above the status bar. Mango's only learns which app is
open. It can't read what's on your screen and sends nothing anywhere. If the switch is greyed out,
use **App info › ⋮ › Allow restricted settings**, as for notification access. Calls, music, timers
and messages also need **Notification Access**.

**Settings** (the *Mango Settings* app) slides up as an iOS-style sheet with search:
appearance (light / dark / automatic), 9 built-in wallpapers or your own photo, icon style and
size, **GUI Scale** (makes all of Mango OS bigger or smaller), grid, dock, gestures, widgets and
weather location, lock screen options, Dynamic Island, hidden apps, and motion & battery options.

## Smooth and light on battery

- The screen runs at 120 Hz while something moves and drops back when everything is still.
- **Motion Blur** (Settings › Motion & Battery): a camera-like blur on fast page swipes and a
  zoom blur when you come back home. The **Strength** slider goes from Off to 100%. Only active while
  moving.
- Folders, menus and search blur the home screen with a single still picture, taken once, instead of
  blurring live on every frame.
- The Mango wallpaper is also set as the phone's wallpaper (Settings › Wallpaper › Use as Phone
  Wallpaper). This stops the flash of another wallpaper when you close an app, and Android draws it
  for free.
- Nothing runs in the background except the Dynamic Island, if you turn it on. It only redraws when
  something changes. Its waveform and clocks tick only while they're on screen, and never with the
  screen off.
- No other services and no timers. Clock widgets refresh once a minute and
  only while visible. Weather updates at most every 30 minutes and only when a weather widget is
  showing. It uses no location at all: the city comes from your time zone, or the one you pick.
- **Follow Power Saving** (on by default) turns on Reduce Motion and Reduce Transparency
  whenever One UI's Power saving is on.

## Lock screen setup

1. Mango Settings → Lock Screen → turn on **Mango Lock Screen**. Mango OS must be your Home Screen.
2. Allow **Notification Access** so notifications and music show up.

How unlocking works: Mango's lock screen sits on top of One UI's lock. If your phone has a PIN or
pattern, Android always shows One UI's keypad after you swipe up. No app is allowed to skip it.
The fast way in is to **touch the fingerprint sensor while Mango's lock screen is showing**: with
**Open on Fingerprint** on (the default), Mango opens straight away, with no swipe and no One UI
screen.

If Android greys out the Notification Access switch ("Restricted setting"), open
**App info → ⋮ (top-right) → Allow restricted settings** and try again. Android does this for
apps installed from an APK file.

## Building it yourself

```
cd android
MANGO_KEY_PASSWORD=… ./gradlew assembleRelease   # key at app/mango.jks → app/build/outputs/apk/release/
```

You need JDK 17+ and the Android SDK (platform 35). Kotlin, minSdk 31, targetSdk 35. The only
library is AndroidX Core.
