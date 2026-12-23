# SONA: a clean Home Screen, Lock Screen and Dynamic Island for the Galaxy A56 (and tablets)

SONA is an Android launcher app (an APK). It mixes the calm layout of iOS, the dot-matrix type and
monochrome look of Nothing OS, and the large widgets and tidy settings of HarmonyOS into one clean
design. It doesn't modify One UI, so you can switch between SONA and One UI Home whenever you want.

## Install

1. Download `SONA.apk` on the phone:
   https://github.com/waza676767-commits/cobra-launcher/raw/claude/samsung-a56-custom-os-at7kcn/android/apk/SONA.apk
2. If Samsung blocks the install, it's **Auto Blocker**: Settings › Security and privacy ›
   Auto Blocker → off, install, then turn it back on. If Google Play Protect asks, tap
   **More details › Install anyway**. Both appear for any APK that isn't from an app store.
3. Open **SONA** from the app drawer and press the big **BOOT** button. Android asks once
   "Set SONA as your default home app?": tap SONA, then **Set as default**. A short setup screen
   then lists two more switches: **Notifications** and **Dynamic Island**. Each is optional, and each gets a green tick once it's on.
   If Android says "Restricted setting", the screen shows the four taps that fix it
   (App info › ⋮ › Allow restricted settings). You only do that once.

**Updating from Mango OS 1.x:** install SONA over it, no need to uninstall. It's the same app
(same package and signing key), renamed, so your pages, folders and settings stay. After an update
Android may switch off the Dynamic Island's accessibility switch; turn it back on in setup.

**Mathy** (optional companion app):
https://github.com/waza676767-commits/cobra-launcher/raw/claude/samsung-a56-custom-os-at7kcn/android/apk/Mathy.apk

A newer APK only installs over the old one if both are signed with the same key. Keep
`mango.jks` and its password private (they're never committed). To make GitHub builds use the key,
add the secrets `MANGO_KEYSTORE_B64` (`base64 -w0 mango.jks`) and `MANGO_KEY_PASSWORD`. Without them,
the workflow signs with a temporary debug key, and you'd have to uninstall before installing that build.

## What's new in 2.3

Polish and fixes across the app:

- **TalkBack:** app icons, folders, widgets and buttons now have names (and badge counts), so
  the screen reader can read the Home Screen; double-tap opens an app, double-tap and hold opens
  its menu. Lock screen Flashlight and Camera buttons are labelled too.
- **Long-press menu** now opens below the app's name instead of covering it.
- **Weather widget** says what's wrong instead of "Weather unavailable": "Tap to choose a city"
  when SONA can't tell where you are, "No connection · tap to retry" when it's offline.
- **App Library:** the Suggestions folder only appears once you've opened a few apps (before, it
  just repeated the first apps alphabetically).
- **Settings:** the Widgets page lists every SONA widget, the City row no longer says "Not set"
  while Automatic is on, Switch Home Screen mentions the Go Back app, About shows this device.

## What's new in 2.2

- **Tablets.** SONA now works on Android tablets and unfolded foldables (600dp and wider), upright
  and sideways. Phones stay upright as before.
  - The home grid gets one more column and turns with the screen, like iPadOS: 5×6 upright is 6×5
    sideways, so a page keeps the same apps. Icons stop growing at a comfortable size, the grid
    stays in the middle, and the dock floats in the centre, only as wide as its apps.
  - Widgets stay square instead of stretching into tall cells; the App Library fits up to six
    folders across; Search, Settings, the setup screen and the widget picker become centred
    columns instead of 1280dp-wide lists.
  - The wallpaper is cropped to fill the screen when the tablet is sideways (no stretching), and
    every frosted surface lines up with it.
  - The BOOT screen puts the button on the left and the log on the right when sideways.
  - The lock screen clock is bigger, notifications sit in a centred column, and the Dynamic Island
    stays visible sideways (on a tablet that's normal use, not a full-screen video).
- **Fix:** an app icon could very rarely be drawn half-finished when two icons from the same app
  package were rendered at the same moment.

## What's new in 2.1

- **BOOT.** Opening SONA from One UI's app drawer shows one big **BOOT** button. Press it and a
  live log scrolls past while SONA switches the phone over: it reads the device (model, Android,
  kernel, chip, memory, screen), renders every app icon in your chosen style, loads the wallpaper
  and home layout, turns the Dynamic Island and lock screen back on if Go Back turned them off,
  and asks Android to make SONA the Home Screen. Then the ring opens up and you land on the new
  Home Screen. Every line is printed after that step has actually happened.
- **Go Back.** After a boot, a **Go Back** app appears. Press **BACK** and SONA switches off its
  lock screen and Dynamic Island (remembering them for the next boot) and opens Android's Home app
  list: pick One UI Home. The Go Back app then disappears; open SONA from the drawer to boot again.
- **What it is not:** it doesn't root the phone and doesn't change One UI's own settings or other
  apps. Android only lets an app switch the Home Screen with your confirmation, and nothing more.
  Rooting a Galaxy A56 means unlocking the bootloader, which wipes the phone and trips Knox for good.

## What's new in 2.0

- **New name and logo.** Mango OS is now **SONA**, with the lightning-bolt **S** logo. The settings
  app is **SONA Control**, the island service is **SONA Dynamic Island**.
- **Four wallpapers included**: **Eclipse** (black glossy curves, the default), **Silk** (white
  swirl on black), **Prism** (grey glass pills) and **Mist** (foggy forest). The generated ones are
  still there (Horizon, Dot, Liquid, Obsidian, Pearl…), plus your own photo.
- **SONA Glass icons** (new default): every app icon becomes a black glass tile with a frosted white
  symbol, a soft glow and a bevelled rim. Also new: **Mono**. Colourful, Dark, Clear and Tinted are
  still in Control › App Icons.
- **A calmer material.** Glass is frosted by default: a soft blur, a light tint and a fine hairline,
  with no lens or rainbow effects. Control › Appearance › **Material** switches between
  **Frosted**, **Liquid** (the 1.5 lens glass) and **Solid**. Buttons press in a little and settle,
  without wobbling.
- **Accent colour.** Red by default, or orange, yellow, green, teal, blue, purple, pink or graphite.
  It colours switches, the clock's minutes, the calendar's weekday and the lock screen's colon.
- **Dot-matrix type.** A new **Dot Clock** widget (hours over minutes, minutes in the accent colour)
  is on the first page. The lock screen clock, battery and weather numbers use the same dots.
  Lock screen clock styles: **Dots**, Glass, Bold and Thin.
- **New widgets.** **Music** (artwork, title, play / pause, a dotted progress bar on the wide size)
  and a redesigned **Batteries** widget with a ring of dots.
- **Dynamic Island 2.0**
  - **Island Hub**: touch and hold the empty island to open a panel with the time, date, a battery
    ring and five buttons: **Torch**, **Ring / Vibrate**, **Camera**, **Capture** (screenshot)
    and **Lock**. It closes by itself after 8 seconds.
  - **Pull down** the empty island to open the notification shade.
  - **Progress ring**: downloads, music and charging draw a dotted outline around the island that
    fills as they progress.
  - **Music**: drag the bar in the expanded island to seek. The artwork's colour glows behind it.
  - With two activities, **swipe sideways** to swap which one is in front.
- **Home screen.** The dock is now a single glass pill. Opening an app zooms softly; unlocking
  brings the icons in with a short, gentle settle. Labels have a stronger shadow so they read on
  light wallpapers.
- **Fixes.** Lint is clean. The Quick Settings tile uses the Android 14 call. Snapshot and theme
  bugs found while testing the new wallpapers.

Design research: Nothing OS 3 (dot-matrix widgets and monochrome icons,
https://www.androidauthority.com/nothing-os-3-hands-on-3488739/), HarmonyOS large folders and
widgets (https://consumer.huawei.com/uk/support/content/en-gb16000464/), and Apple's Live
Activities and Dynamic Island guidance (https://developer.apple.com/news/?id=mis6swzt).

## Permissions

| What | Why | How |
|---|---|---|
| Internet | Weather | Granted at install |
| Set wallpaper | Use the SONA wallpaper as the phone's | Granted at install |
| Notification Access | Lock screen, badges, music, Dynamic Island calls and messages | Optional switch in setup |
| Accessibility (Dynamic Island) | Drawing around the camera | Optional switch in setup |
| Default Home app | Being your Home Screen | Optional, Android's own sheet |

## Switching between SONA and One UI Home

- **SONA Control → Switch Home Screen** opens Android's default home app list.
- **Quick Settings tile:** pull down the panel, tap ✎ (edit) and drag **Switch Home** in. One tap
  then takes you to the picker.
- If you're on One UI Home, open **SONA** from the drawer to use it without changing anything.

## What's in it

**Home screen**
- iPhone-style pages, with the **App Library** after the last page: a search bar and every app
  sorted into groups (Suggestions, Recently Added, Social, Entertainment, Productivity…).
- 4×6 grid sized for the A56's tall 20:9 screen. You can change it to 5 columns or 5/7 rows.
  On a tablet the same setting gives one more column (5×6 by default), turned with the screen.
- Glass dock (4 or 5 apps) and a **Search** pill that turns into page dots while you swipe.
- Long-press an icon for its menu (app shortcuts, App Info, Hide, Uninstall). Long-press and
  drag to rearrange: icons slide out of the way. Drop one icon on another to make a folder.
  Hold at the screen edge to move to another page.
- Long-press empty space to enter edit mode: **+** adds widgets, ⚙ opens settings,
  **Done** finishes.
- Swipe down anywhere to search apps.
- Six icon looks: **SONA Glass**, **Colourful**, **Mono**, **Dark**, **Clear** (frosted glass) and **Tinted**.
- Notification badges on icons (number or dot).

**Custom icons & names (Mathy)**: open Mathy, pick any app, give it a new name and a new icon:
a ready-made look (Math, Calculator, Notes, Geometry…), an emoji or letters on a colour, a photo,
or another app's icon. SONA picks it up instantly everywhere: Home Screen, dock, folders,
App Library, Search (it finds the new name, not the old one) and lock screen notifications.
Shortcut: long-press an app in SONA › **Change Icon & Name**. **Reset to Original** in Mathy
undoes it. Uninstalling Mathy puts every app back to normal. Android only lets the home screen app
show custom icons, so the changes appear in SONA, not in One UI Home.

**Widgets**: Dot Clock, Weather, Music, Clock (analog / digital), Calendar (day / month) and
Batteries in small, medium and large sizes. You can also add normal Android widgets from any app.

**Lock screen**: a big clock (dot-matrix, glass, bold or thin) with the date, small widgets (battery, weather, alarm, date),
your notifications as glass cards (swipe sideways to clear, tap a stack to expand), music
controls, a flashlight button and a camera button.

**Dynamic Island**: a black pill around the front camera that morphs like the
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
settings. Pick **SONA Dynamic Island** and turn it on. An accessibility service is the only way an
app is allowed to draw around the camera, above the status bar. SONA's only learns which app is
open. It can't read what's on your screen and sends nothing anywhere. If the switch is greyed out,
use **App info › ⋮ › Allow restricted settings**, as for notification access. Calls, music, timers
and messages also need **Notification Access**.

**Settings** (the *SONA Control* app) slides up as an iOS-style sheet with search:
appearance (light / dark / automatic, material, accent colour), built-in wallpapers (4 photos and the generated ones) or your own photo, icon style and
size, **GUI Scale** (makes all of SONA bigger or smaller), grid, dock, gestures, widgets and
weather location, lock screen options, Dynamic Island, hidden apps, and motion & battery options.

## Smooth and light on battery

- The screen runs at 120 Hz while something moves and drops back when everything is still.
- **Motion Blur** (Settings › Motion & Battery): a camera-like blur on fast page swipes and a
  zoom blur when you come back home. The **Strength** slider goes from Off to 100%. Only active while
  moving.
- Folders, menus and search blur the home screen with a single still picture, taken once, instead of
  blurring live on every frame.
- The SONA wallpaper is also set as the phone's wallpaper (Settings › Wallpaper › Use as Phone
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

1. SONA Control → Lock Screen → turn on **SONA Lock Screen**. SONA must be your Home Screen.
2. Allow **Notification Access** so notifications and music show up.

How unlocking works: SONA's lock screen sits on top of One UI's lock. If your phone has a PIN or
pattern, Android always shows One UI's keypad after you swipe up. No app is allowed to skip it.
The fast way in is to **touch the fingerprint sensor while SONA's lock screen is showing**: with
**Open on Fingerprint** on (the default), SONA opens straight away, with no swipe and no One UI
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
