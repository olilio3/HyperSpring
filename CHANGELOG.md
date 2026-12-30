# Changelog

## 3.8.0-beta1

Test version, for HyperOS 3. Everything new is off until you turn it on, except what is marked as part of the iPhone-style notification center, which comes with it.

**New (experimental)**
- iPhone-style icon entrance (Launcher): when you unlock, the icons come from very close and fall into place, the ones in the centre first. With the iPhone-style notification center, also when you close it: the harder you swipe up, the more they bounce. Off by default. Portrait only.
- Stacked notifications, with the iPhone-style notification center: the ones that don't fit are kept in a stack at the bottom and come out as you scroll. It also works on the lock screen: swipe up on the stack to see the rest; anywhere else unlocks as usual. Each has its own switch.
- Glass cards, with the iPhone-style notification center: notifications are liquid glass and bend the lock wallpaper along their edges. They follow the "Liquid glass" settings and have their own switch.

**Changes**
- iPhone-style notification center: when you close it, the lock wallpaper leaves with the sheet instead of changing at once at the end.
- Swiping from the control center to the notifications now brings the whole sheet (wallpaper, clock and cards) along with your finger, instead of showing it only when HyperOS finished.
- The app is ready to be translated into Chinese. The texts are in `app/src/main/assets/i18n/zh.json`; the language will show up in About once they are translated.

**Fixes**
- iPhone-style notification center: a very quick swipe up could leave it open.
- iPhone-style notification center: closing it with the Home button could show the texts over the home screen for a moment.

## 3.7.3

**New (experimental, off by default)**
- iPhone-style notification center (System UI, Notifications). When you pull down notifications with the phone unlocked, a sheet of clear liquid glass comes down stuck to your finger; its edge bends the icons behind it, also sideways, and splits their colours a little. Fully open, your lock screen wallpaper appears behind the list. You can catch it halfway and send it back. It stays out of the way (plain HyperOS panel) on the lock screen, in landscape and in battery saver.
- Lock screen clock in notifications (on with the above). Your own lock screen clock, in glass, sits above the cards and scrolls away with them.

**Changes**
- iOS 26: "Open and close speed" at 1.00 now moves like 0.50 did before, which is the pace that feels right. If you had lowered the speed for iOS 26, set it back to 1.00 (other styles have not changed).
- iOS 26 shape redone, fitted row by row to the outline of the card in a video of a real iPhone (Phone, first dock slot; nine frames, opening and closing). The corners are now big and almost circular, rounder on the side away from the icon; the side next to the screen edge stays almost straight and the other one curves in. Opening straightens little by little until it fills the screen. Closing shrinks straight and only bends near the icon, and the icon itself flies bent and settles as it lands. With Strength at 2.2 (the default) the outline is on average 0.8 % of the card's width away from the iPhone's; before, 1.3 %.
- iOS 26 pace: the card leaves fast and slows down little by little until it fills the screen (opening) or lands in its icon (closing). Half of the way takes about 0.11 s and the whole movement about 0.8 s, most of it the gentle ending. The shapes it goes through are the same; only the pace changes.
- iOS 26 opening is smoother. It now has its own motion instead of following the launcher's, which arrived unevenly while an app was starting (the card went slightly back and forth near the end). Leaving or reopening halfway no longer jumps.
- Fixed the end of the iOS 26 opening being cut: the launcher finished first and showed the app at full screen with the card still at 97 %.
- Fixed two icons showing for a moment when opening an app with iOS 26.
- iOS 26: the card no longer jumps on its first frame when it starts opening (it went from still to full speed at once, about 300 px in one frame); it now picks up speed over two or three frames.
- iOS 26: smoother when you reopen an app while it is closing, or leave it again right after: the card no longer jumps to where the launcher had it, the shape no longer changes in steps, and the app comes back live at the end instead of looking frozen.
- iOS 26 on screens longer than the iPhone's (most Xiaomi phones): the card in flight now has the iPhone's proportions instead of being longer; the extra height of the screen is added at the end of the opening. Closing: the app shrinks whole and is only cropped at the bottom when it is already about two thirds of the screen wide, like on the iPhone.
- iOS 26 closing, compared frame by frame with a video of a real iPhone (Music and Phone from the dock): the card turns into the icon earlier, while it is still about twice the icon's size, and the icon flies the last stretch into its place on its own. Before, it stayed the app until it was almost on the icon. The card also heads down to the icon sooner (it barely rises at the start), so the icon appears where it does on the iPhone and not in the middle of the screen.
- New liquid glass style "iOS 26 (videos)", measured piece by piece against videos of a real iPhone control center with the same wallpaper behind. A new "Ambient tint" setting tints the glass with the average colour of what is behind it, like the iPhone, instead of whitening it, so it no longer looks milky or like a magnifying glass. The edge light now matches the iPhone's (brighter at the top and bottom, faint on the sides), and there is an optional thin dark line on the edge. The floating notification, the PIN keypad and the app preview use the same tint. With the other styles nothing changes.
- Control center glass: vivid colours behind the glass now stay vivid, like on the iPhone (yellow looked washed out). The veil only evens out the light and no longer greys the colour. "iOS 26 (videos)" uses it, with a cleaner edge: no second inner ring and a slightly darker outline. Only styles with "Ambient tint" change.
- "iOS 26 (videos)" glass style: the pieces stand out more, like on the iPhone. The background behind the control center is darker, and the edge light no longer fades out on the diagonals of round buttons. With the iOS Control Center mod, the connection buttons that are on (Wi-Fi, data, Bluetooth) now have a glass edge too instead of looking flat.
- "iOS 26 (videos)" glass now really bends what is behind the edge, like the iPhone: near the edge you see what lies further in. Before, the whole bend was hidden under the edge light. The edge light also takes the colour of what is behind it and is softer on the sides.
- "iOS 26 (videos)" glass edges: the edge light is now a clean, whiter line like on the iPhone instead of fading inwards, and the dark hairline around it is thinner so it no longer covers half of the light.
- Control center glass: the round buttons (and, more faintly, the wide pills) showed two edge lines. The second one was a thin white edge that the iOS Control Center mod draws on each button, on top of ours. HyperSpring now leaves it out only where it already draws its own edge; with the glass off, the mod draws it as always.
- iOS 26: no more bounce when landing. Like on the iPhone, the icon arrives from slightly bigger and settles at its size; before, it shrank to about 80 % of the icon and came back.

**Fixes**
- After a reboot, System UI could stay with the default settings and the app said "Active in launcher only", even though it was hooked. When Android compiles System UI it can drop the call HyperSpring was waiting for to read your settings; there are now two more ways to start.
- Closing an app is now seen whole. The animation started counting before it was really on the screen (the launcher keeps the GPU busy when it comes back), so for about a tenth of a second there was an empty home screen, or the card showed up halfway, already small and bent. Now the app stays still until the first frame of the animation is ready, and the movement starts from there.
- Control center: shorter freeze when opening it with liquid glass on. The glass of every piece was prepared from scratch on each opening; now it is reused.
- Sometimes (about 1 in 14 opens in our tests) the genie did not show up until the end and the plain HyperOS animation was seen instead. The drawing thread was asking the system whether the app was still open, and right when an app starts the system can take over half a second to answer. Another thread asks now.
- iOS 26 opening: HyperOS's own growing icon showed behind the bent sheet for about a tenth of a second; it now waits still on the icon and is hidden as soon as the sheet is on screen.
- Opening no longer flashes the home screen and an empty window at the end when the app takes longer to start than the animation: the last image of the app stays until its real window has drawn.
- A stiff jump at the end of opening an app: the window reached full screen, shrank back for a frame or two (rounded, at about 97 %) and then filled the screen again. When the genie handed the real window back to HyperOS, the window still had the position of HyperOS's own animation, which is slower. Now it is already placed full screen, hidden under the genie, a few frames before.
- Genie missing in some apps (Instagram, Gallery, Security…) until the launcher restarted (#88). Those apps protect only some of their screens against screenshots (disappearing messages, private album, app lock); after visiting one once, HyperSpring left the whole app without the genie. Now the app gets the genie back as soon as one of its screenshots comes out fine (the one taken when you swipe it closed), and in any case after 5 minutes.
- System UI and control center showed "Not detected" although they were hooked (#83). After a reboot they load before the phone is unlocked, when the app cannot be reached yet, and their "loaded" message was lost. It is now sent again once the phone is unlocked.

## 3.7.2

**Changes**

iOS 26 opening and closing animation measured frame by frame against a real iPhone 18 Pro (four opens and four closes of the same app):

- Opening follows the physics measured on the iPhone (Phone app from the first dock slot, edges measured frame by frame): the size follows a critically damped spring of about 0.25 s, the height lags a little behind the width (so the card starts wider and lower), and the center goes ahead of the size (0.13-0.14 s), so the window moves quickly a little toward the middle and finishes growing there, like on the iPhone, instead of growing out of the icon. Closing goes from 0.27 s to 0.24 s.
- The window comes out of the icon as a small copy of the app and grows diagonally to fill the screen, from wherever the icon is. Before it came out flat, travelled to the center and only stretched there.
- Closing redone like the iPhone: the app shrinks almost in place (it even rises a little) and only then drops into the icon, and it stays the app until the very end. Before, it waited for the window screenshot and showed up already next to the icon ("it snaps into the icon").
- The card is the app from the first frame instead of the icon growing first.
- New: the home screen blurs behind the app while opening and closing (setting "Home screen blur", iOS 26 only). HyperSpring draws it itself, so it also works on phones without window blur; with a live wallpaper there is no blur.

- With the default Strength (2.2) the sheet now bends as much as on iOS 26 (it bent about three quarters of that). Higher values bend it more.
- iOS 26 closing, depending on where the icon is: with the icon at the bottom the window becomes a trapezoid that is narrower at the bottom, with the icon at the top an upside-down one, and with the icon in the middle it stays almost straight (before it narrowed in the middle). The sides curve very slightly inward, like the iOS pill (before they bulged slightly outward).
- iOS 26: the window lands in its icon with a small bounce: it goes a little smaller than the icon and comes back.

**Performance**
- Smoother opening and closing: each new screenshot of the window is now prepared on the GPU as soon as it arrives, between two frames. Before, the next frame paid for it (5-9 ms on a Mali-G52) and often skipped a refresh.
- The log no longer counts as stutters the refreshes that are skipped on purpose because nothing moves (5-6 false stutters at the end of every close). Those false stutters also made "Automatic resolution" lower the sharpness for no reason.

**Fixes**
- iOS 26: the window bends as soon as you swipe home. What was left of the finger after letting go held the bend back for the first frames and then made it grow late.
- iOS 26: closing no longer slows down halfway and then speeds up again. When the window was already shrinking (for example with the home button), the animation started over with the small rise and pause of the beginning; it now carries on with the movement it already had.
- iOS 26: the end of the close no longer jumps. The bend switched off in the last three frames and the card lost half its height at once; it now fades out from 40 % of the way, so the height goes down evenly into the icon.
- iOS 26: when a closing app keeps going to its icon on its own (because another app opens meanwhile), it no longer jumps: it continues from what you see.
- The blurred home screen behind the animation is no longer zoomed and shifted after an app was opened in landscape.
- The light edge of the iOS 26 card no longer glows too much where the card is translucent.
- iOS 26: closing with the home button no longer jumps back. The window shrank to about 70 % while the screenshot was being taken, then came back to almost full screen when the animation appeared, and shrank again. It now continues from the size you see.
- iOS 26: the window is now drawn as a sheet that bends over the home screen, not as a flat shape. Each part of the window arrives a few milliseconds apart: when opening, the side away from the icon gets there first and the icon side a moment later; when closing, the icon side touches the icon first and the rest follows. The sides bend differently depending on where the icon is (bottom, top or middle), the app inside bends with the sheet, and the parts that lean back get a little darker. The icon itself never bends. The home screen darkens much less behind it (20 % instead of 45 %). Measured against a slow-motion iOS 26 video: the sides stay almost straight (about 10-15 % narrower on the icon side, like a card tilted in perspective), the app inside is never squashed and the card is not darkened.
- Opening an app that has not drawn yet (for example Settings after Android closed it) no longer turns into a black card halfway: the window keeps showing the app's last image, or its icon, until the app draws, and only then is handed back.
- iOS 26: the window no longer looks like a flat square. It keeps the icon's round corners on the way and only takes the screen corners at the end, the corners are continuous like on the iPhone (not quarter circles) and as round as on iOS 26 (they looked about half as round before), and it has a soft shadow and a thin light edge that separate it from the blurred home screen. Both fade out at full screen.
- Opening no longer ends with a blurred flash and the app at 95 % growing slowly: when the app draws its first screen, MIUI started a second animation of the window that is now kept at full screen.
- iOS 26: the window no longer goes off the screen and then back to the center when the icon is near an edge (for example the first dock slot). Like on the iPhone, it is pushed inside the screen and the edge next to the icon stays on the screen edge.
- Opening no longer shows a black empty card for a moment when the saved image of the app was empty.
- The last image of an app is now also saved when you close it with the home button (before, only with the gesture), so it opens with its image instead of the icon growing and the app fading in from black.

## 3.7.1

**Fixes**
- Control center glass: while opening, it no longer shows for a moment the background of the previous time you opened it. Until the new screenshot is ready it keeps the HyperOS blur, and then the glass fades in.
- The control center glass shows up faster: the screenshot behind it is now blurred on the GPU (with a fallback to the CPU), the capture thread no longer waits behind other work, and it is delivered first to the main thread. On a Redmi 14C it went from about 0.3 s (and over 1 s on a busy phone) to 0.06–0.2 s.
- PIN pad glass appears sooner after the keyboard shows.
- iPhone-style volume bar: its glass no longer pulses between the HyperOS blur and the liquid glass.
- Fluid clock: the digits now fly on their own spring to the clock widget instead of following the home screen zoom, which made them stutter. The widget appears once the home screen has settled.

## 3.7.0

**Sorry for the long wait since 3.6.0.** This one took much longer than planned, but it is a big update: it gathers everything built since then (development builds 3.7.0 to 3.10.58, never published one by one), the new **iOS 26** animation style and many fixes.

**New**
- **iOS 26 style** for opening and closing apps, measured frame by frame from iOS 26: the icon grows in place and stretches into a pill with very round corners until it fills the screen, with the app fitted to the width (not squashed). The icon side is a little narrower and leans towards the icon (more with **Strength**), the home screen dims behind, and it has its own springs, without bounce, like iOS. **Speed** still applies on top. The **iOS 26** system mode now uses it.
- The previous iOS style is now called **iOS 27 (legacy)**. It works the same.
- **Curved sides** in iOS 26 and iOS 27 (legacy): while the window grows out of its icon or shrinks back into it, its sides follow a smooth curve instead of straight lines. The wide end stays wide for longer and the window narrows softly towards the icon, like iOS. When the window settles the sides are straight again.
- **Fluid clock:** when you unlock, the lock screen clock digits fly into the clock widget on the home screen.
- **Unlock zoom:** the home screen zooms in when you unlock, like iOS.
- **iPhone-style volume bar** (System → Volume, in testing): it is born small at the screen edge next to the keys, grows with springs, turns into a thin round line while you change the volume, grows again when you touch it, stretches like rubber at the limit (with a short vibration) and goes back into the edge. Press and hold it to open the full sound panel. It has its own liquid glass: very saturated, light rim and a see-through white fill, like iOS.
- **Glass PIN pad** with iOS layout, touch light, bouncing keys and iOS-style dots and error shake; **glass sheet** that follows your finger when you swipe up on the lock screen; **glass lock screen clock**.
- **Liquid glass behind transparent icons** (icon packs with frosted glass icons), with its own blur and quality.
- **App drawer like HyperOS 4**: immersive list up to the screen edges, progressive blur at the edges and a floating liquid glass search bar.
- **Copy only part of the log** (home screen or system).

**Fixes**
- iOS 26: the app no longer ends bigger than the screen and springs back, and the window no longer swings to the side opposite the icon. The live app comes back sooner (it used to show a frozen screenshot for up to a second).
- iOS 26: while an app is still starting, the icon keeps growing in place instead of showing a black shape.
- iOS 26 with transparent (glass) icons: the window closes into a solid glass icon tinted by the wallpaper, instead of a grey square with the app inside.
- Transparent icons no longer redo their glass on every frame while an app opens or closes (less lag).
- Glass lock clock: it appears with HyperOS's own animation from the always-on display again, instead of popping in at full size.
- iPhone-style volume bar: no more double frame in the expanded sound panel.
- iOS 26: when closing, the icon now appears smaller (about 1.5 times its size, as in iOS) and lands in about a tenth of a second, with its own spring, instead of slowly shrinking from almost three times its size.
- iOS 26: dragging with the finger, the bottom edge stays under the finger and the shape stays straight (it used to float above the finger and switch sides).
- iOS 26: no more see-through bites at the icon's corners while it fades into the app, no stretched last row on the narrow side, and no jump when the genie takes over the window while closing.
- Apps protected against screenshots (banking, passwords…) showed a black shape in the genie, because their screenshots come out black. The genie now notices and leaves those apps to the normal HyperOS animation.
- Genie close on some Android 16 phones (Xiaomi 17 Ultra, HyperOS 3.0.303): after ~20 seconds it showed an empty window outline. The screenshot taken at the start of the gesture sometimes arrived empty; now it is checked and retaken (#73).
- Settings no longer lost after a reboot; genie on HyperOS 2 launchers; folder resizing on HyperOS 4 is back; many fixes for the control center, the glass clock and icons that stayed small after closing an app.

The details of every development build follow.

## Development builds (not published)

### 3.10.58

- **The volume drop is removed** (setting "Comes out like a drop"). A version with a bump on the screen edge and a neck was tried; it was hard to make look right (the bump and neck could not be real glass and were drawn over the window) and did not add enough. The bar just grows again.
- **The Experimental section and the light wave are removed**: the wave was the only thing in it, and waves tend to get tiring after a few days.

### 3.10.57

**New**
- **Experimental section** in the settings: eye-catching effects that may tire your eyes or that you might turn off after a few days. They come off and have a short note on top.
- **Light wave when the volume opens** (Experimental): a soft ring of light comes out of the screen edge next to the volume bar and fades. It stays near the bar and never reaches the edges of the volume window, so it is never cut off.
- **The volume bar comes out like a drop** (on by default, can be turned off): its edge side stays stuck to the screen edge while it comes out, stretches, then comes off with a small wobble. The icon is not stretched.

**Fixes**
- **Invisible touch area after the volume bar left**: HyperOS keeps its window for a while after our bar is gone, and touches there did not reach the app below. Once the bar is fully gone, touches now pass through; the window takes touches again as soon as the bar comes back.
- The volume bar's setting description was out of date (it said "little refraction" and did not mention touching the thin line, the light rim or the see-through fill).

**Docs**
- Test list (`docs/PRUEBAS.md`) for the iPhone-style volume bar.

### 3.10.56

**Fixes** (iPhone-style volume bar)
- **The glass popped in late and not cleanly**: the picture of what is behind the bar takes about a third of a second, and the glass then appeared all at once. It now fades in smoothly (about 0.2 s) when that picture arrives.

### 3.10.55

**Changes** (iPhone-style volume bar)
- **Stronger liquid glass**: the glass was there but hard to notice. More edge refraction (28 dp over a 20 dp band), more magnifying and colour dispersion, a bit less blur, and a brighter light rim.
- **More see-through white fill**: 55 % white instead of 65 %, so the background shows more through the filled part.

### 3.10.54

**Fixes** (iPhone-style volume bar)
- **Press-and-hold did not open the full sound panel**: the fake tap went straight to the hidden expand button, which HyperOS does not handle there. It now goes to the whole window at the button's place, like a real tap, with the button briefly made touchable (still invisible). The log says whether something took the tap.
- **The white fill still looked solid**: HyperOS can put the fill's opacity back when it draws, so it is now set again every frame, and a bit more see-through (65 %). If the fill ignores its opacity, the whole slider is made see-through instead. The log describes how the slider is drawn.

### 3.10.53

**Changes** (iPhone-style volume bar)
- **More liquid glass, less plain blur**: the volume bar's glass bends what is behind it much more (edge refraction 20 dp over a 16 dp band instead of 6 over 8), with a little magnifying and colour dispersion, and slightly less blur.
- **See-through white fill, as on iOS**: the white filled part of the slider is now a translucent white layer, so the refraction of what is behind it is still visible through the filled part. The log notes how HyperOS draws the fill (if it cannot be made see-through, it says why).

### 3.10.52

**Fixes**
- **No glass on the iPhone-style volume bar**: the log from 3.10.51 showed the bar's glass marked as covered by a child (`why=hija`). The child was the slider, which fills the whole bar but has no glass of its own. In the volume window, a piece without glass no longer hides the glass of the piece around it.

### 3.10.51

**Changes** (iPhone-style volume bar)
- **Touching the thin line makes it big** while your finger is on it, so it is easy to drag; when you let go it goes thin again and then leaves. Dragging no longer turns it thin under your finger.
- **Light rim on the glass**: a thin bright edge, stronger at the top, that follows the bar's round shape and glows more while the bar moves (growing, thinning, push and stretch).

**Diagnostics**
- Each time the bar appears (the first 3 times, then only when it changes) the log notes the state of the glass in that window: whether there is a capture, each glass piece with its size, why it is or is not drawn, and whether MIUI's grey blur is still under it.

### 3.10.50

**Fixes**
- **The thin volume line had square-looking ends**: the visible slice was taken from the edge of HyperOS's pill, whose own big rounded ends cut it into a lopsided shape. The slice now comes from the middle of the pill (so its ends are our own round caps) and the whole bar is moved so the line still sits against the screen edge. It morphs smoothly from the big bar into the round line.
- **Thinner line while changing the volume**: 30 % of the bar's width instead of 45 %.

### 3.10.49

**Fixes** (found in a screen recording of 3.10.48)
- **The three dots were still there and press-and-hold did nothing**: the expand button has no click listener on HyperOS 3, so it was not recognised. It is now found by its name (`volume_expand_button`), hidden, and press-and-hold sends it a tap. Holding also works on the icon, and the release no longer turns into a tap (on the icon it muted the volume).
- **Jagged, saw-tooth edges** while coming in, leaving or stretching: the pill is always clipped with a smooth rounded rectangle again (the shape used since 3.10.47 is not anti-aliased).
- **Coming in, the bar went 37 % too wide and past the screen edge**: width and height now share the same spring, with a small overshoot.
- **The small pill looked like a square smudge**: less blur (14 px instead of 24) and only while it is really small.
- The rubber stretch narrows the bar by cutting it instead of squeezing it, so the ends stay round.

### 3.10.48

**Changes** (iPhone-style volume bar, as asked after testing 3.10.47)
- **Comes out of the volume key like the iOS 27 notifications**: born as a small, blurry pill against the screen edge by the key, it grows into the bar with a loose spring (the width overshoots a little and settles).
- **Big when it appears, narrower while you change the volume**, and when left alone it **goes back into the key** (shrinks, blurs and fades) instead of staying as a thin line. Another press brings it out again.
- **No three dots**: press and hold the bar to open the full panel. The dots come back when the full panel is open (they close it).
- **Its own liquid glass**: quite saturated, little blur and little refraction (fixed values, only for this bar; the rest of the glass keeps the "Liquid glass" settings).
- While you are touching the bar it does not leave.

### 3.10.47

**Fixes** (found in a screen recording of 3.10.46)
- **The bar stretched, shook its icon and vibrated without being at the limit.** On each press Android also reports the volumes linked to the one shown (system, notifications…), and some of them were already at their maximum, so they were taken as presses at the limit. Now only the volume the panel shows counts, and the same change arriving twice counts once.
- **The rubber stretch was far too long** (those extra reports piled up): it now never goes past 16 %.
- **Pointed, bullet-like ends** while stretched or leaving: the corners are now drawn so that they look round on screen whatever the stretch (Android 13 and later).
- **The three dots on top stayed floating next to the thin line**: the icon and every loose piece on top of the pill now fade out as it narrows, and get back HyperOS's own transparency afterwards.
- The log lists which pieces fade with the thin line (to check it on other HyperOS versions).

### 3.10.46

**Changes**
- **"Drop" volume bar (iPhone style), reviewed against a design mock-up:**
  - when it narrows a lot (coming in, at rest as a thin line, going out) the pill is now **cut** from the inner side instead of squeezed, so its ends stay perfectly round (before they turned into flattened ovals);
  - the shadow narrows with it, so a thin line no longer sits on a wide shadow;
  - scaling is only used for the small moves (the push on each press and the rubber stretch).
- Less work on every frame of the bar (two position lookups per frame that were never used are gone).

### 3.10.45

**Changes**
- **iPhone-style volume bar, closer to iOS:**
  - after about a second without pressing, it slims down to a thin line against the edge and its icon fades out; another press (or dragging it) makes it wide again;
  - at the maximum or minimum, the speaker icon shakes, as well as the rubber stretch;
  - the white light on each press is gone (iOS has none).

### 3.10.44

**Fixes**
- **Found and fixed: System UI restarted at the maximum or minimum volume with the iPhone-style bar.** Pressing a key at the limit scheduled the stretch to be released 380 ms later, and that piece of code called itself over and over until System UI ran out of stack (`StackOverflowError`). The crash log added in 3.10.41 pointed straight at it. The vibration was not to blame (3.10.40 guessed wrong).
- "Vibrate at the limit" is on by default again (it now goes straight to the vibrator, as since 3.10.40).

### 3.10.43

**Fixes**
- **The saved System UI crash really reaches the log now**: it is written 8 s after System UI starts (when sending lines to the app already works), split into pieces under the app's 400-character limit per line, and it is only deleted after being written (3.10.42 lost it).

### 3.10.42

**Fixes**
- **The saved System UI crash now survives "Copy log" with only the System UI part**: the error is written on a single line (its stack lines had no `[sistema]` mark and were filtered out, so 3.10.41 showed the warning with nothing after it).
- The volume bar writes one log line when it reaches the maximum or minimum, to see how far it got before a crash.

### 3.10.41

**Fixes**
- **System UI crashes are now written down.** When System UI closes because of an error nobody caught, the error is saved and shows up in the app log (About → Copy log) after it restarts, with the exact place it failed.
- **Volume bar, more guards against the System UI restart at the maximum or minimum:**
  - if System UI closes less than 3 s after a volume key with the iPhone-style bar on, the bar is not loaded again in this version;
  - only the volume panel itself is watched (the "high volume" warning and other windows with "volume" in their name were caught too);
  - the light and the pill shape, which are drawn inside HyperOS's own drawing, are guarded.

### 3.10.40

**Fixes**
- **Volume bar: the phone rebooted when the volume reached its maximum or minimum.** The vibration at the limit was asked through the volume window (`performHapticFeedback`), which is handled by the system core (system_server), so a failure there restarted the whole phone. It now goes straight to the vibrator, at most once every 150 ms, inside a guard that turns it off if it fails once.
- "Vibrate at the limit" is now **off by default** until it is confirmed safe.

### 3.10.39

**Fixes**
- **iPhone-style volume bar, safer after two boot loops with 3.10.38**:
  - it does nothing during the first 20 s after System UI starts;
  - it is not loaded at all if System UI has already restarted twice in a row (before safe mode kicks in at three);
  - every piece of it that runs from HyperOS code is guarded, so an error is logged and the bar turns itself off instead of taking System UI down.

**Changes**
- **Smaller, fully rounded volume bar**: new "Bar size" setting (default 82 % of HyperOS's) and pill-shaped ends (the whole bar, glass included, is clipped to a pill; the light follows the same shape).
- **Hide silent and do not disturb** (on by default): the two round buttons above the bar are hidden before they are drawn (they keep their space and cannot be tapped by mistake). They are still in the control center.
- Turning the bar off puts everything back as HyperOS had it.

### 3.10.38

**New** (in testing, off by default: System UI → Volume)
- **iPhone-style volume bar**: everything moves with springs, no fixed durations.
  - **Entry**: the bar is born against the edge by the buttons (narrow and a little shorter) and comes off it with a barely visible bounce.
  - **Each press** pushes it: it widens a little and moves inwards, and a soft white light comes out of the edge on the button's side (upper part for volume up, lower for volume down) and fades across the bar.
  - **At the limit** (maximum or minimum): a short, crisp vibration, and every extra press stretches the bar towards that side like rubber (less each time), getting thinner to keep its "volume"; it springs back when you stop.
  - **Exit**: while HyperOS fades it out, it tucks back into the edge at the same pace.
  - Only drawing properties of a container HyperOS does not animate are changed (nothing is measured or laid out again). Parts are found by their resource names, not class names. The expanded panel is left alone. If it fails repeatedly it turns itself off.
  - Settings: on/off, "Vibrate at the limit" and "Stretch amount".
- The volume panel diagnostics of 3.10.37 are removed.

### 3.10.37

**Diagnostics**
- **Volume panel structure**, to build the iPhone-style volume animation later (the bar comes out of the pressed button, stretches at the limit and vibrates). It only looks: it notes the title of each new System UI window once, and, for the volume window, its view tree each time its shape changes (up to 4 times): class and parents, id, position, size, visibility, transparency, scale, background, texts and slider values. It goes to the log as "volumen: …".

### 3.10.36

**Fixes** (rest of the icon glass review)
- **Glass on icons no longer blinks when going back to the home screen**: the icon is checked again but keeps its glass until the new check says otherwise (before it was cleared and came back after the check, or up to 2 s later with some themes).
- **Sharper background with big wallpapers**: the wallpaper is now reduced in halves before the last smooth step. Reducing a 12 MP photo in one go skipped pixels and looked grainy, which was hidden before by the blur.
- A drawing error in the icon glass is written to the log only once, not on every frame.

### 3.10.35

**Fixes** (from a review of the glass on icons)
- **Icons sometimes used the folders' blurred background**: the sharp background was asked for after the wallpaper had started loading, and if the loading finished first it was never prepared. It is now asked for first, and the loader prepares it if it is missing.
- **Double rim around glass icons**: the glass shader still drew its own rim, light, dark line, stretched edge and a slight magnifier on icons. Icons bring their own rim, so on icons all of that is off now.
- **No chromatic aberration on icons** (0 instead of 5 %): with any colour split the shader read the background 7 times with plain filtering, which looked faceted; without it, it uses the smooth 4-read path (also cheaper).
- **Changing the wallpaper now updates the icon glass** right away (before, without folders on screen, it kept the old wallpaper until the launcher restarted).

### 3.10.34

**New**
- **Blur and quality of the glass on icons**: two new settings in Folders, "Icon blur" (0–30 dp, default 0) and "Icon glass quality" (25–100 %, default 100 %, almost one background point per screen pixel). The rest of the icon glass still uses the folders' values.

### 3.10.33

**Changes**
- The 3.10.31 change to how transparent icons are analysed is undone (icons are drawn into the 64×64 test image again, as before). The small icon after closing an app came from the theme's own open/close animation, not from HyperSpring.

### 3.10.32

**Changes**
- **Glass on transparent icons, sharper**: no blur at all (it refracts a sharp copy of the wallpaper, one sample per dp, prepared only when icon glass is on) and the colour separation is almost nothing (5 % of the folders'). Folders keep their blur.
- **Log page**: the buttons are now at the top and the log is in a fixed-height box with its own scrolling. It starts at the end (the newest lines) and has a bar on the right that can be dragged to jump anywhere.

### 3.10.31

**Fixes**
- **Icon that stayed small for almost a second after closing an app** (with some icon themes, such as Super26): to check whether an icon is transparent, the glass behind icons drew it already shrunk to 64×64 (about 56 % of its size). Animated theme icons keep their last drawing, so they stayed small on the home screen until they drew again. The icon is now drawn at its real size and only the copy is shrunk, and its bounds are never changed, so it works with every theme.

**Changes**
- The diagnostics of 3.10.28–3.10.30 are removed.

### 3.10.30

**Diagnostics**
- **Icon that stays small after closing an app, third step**: the 3.10.29 log showed that none of the icon's own values change (its drawing scale stays 1.0). The log now also notes old-style view animations and animation matrices (they shrink a view while drawing without changing its scale), the icon's inner objects one level deep, whether the genie is still on screen, and it looks more often (0.06 to 1.3 s).

### 3.10.29

**Diagnostics**
- **Icon that stays small after closing an app, second step**: the 3.10.28 log showed that MIUI does not leave its floating icon behind and that the icon view itself keeps its size (scale 1). So the drawing inside the icon must be what shrinks. The log now also notes the icon's drawing box, its internal fields (scale, animation, size…) when the genie ends, and which of them change in the next second. If the genie did not know the icon, it asks MIUI for it. Up to 15 closes after a restart.

### 3.10.28

**Diagnostics**
- **Icon that stays small after closing an app**: with some icons (Settings, Calendar…), after the genie the icon is shown at about 60 % of its size for almost a second and then jumps back. This version only measures what happens in that moment (nothing changes): the real icon's size, scale and visibility when the genie ends and 0.15, 0.5 and 1 s later, whether MIUI still shows its floating icon after the genie, and when it shows the real icon again. It goes to the log as "cierre: …" (first 8 closes after a restart).

### 3.10.27

**Changes**
- **Bigger "H" in the app icon**: the H and its spring are 28 % bigger (they used to fill less than half of the icon), so the icon is easier to recognise at small sizes. The round icon grows a little less (20 %) to keep a margin inside the circle. The logo in the app (About, intro and update sheet) uses the same size.

### 3.10.26

**Fixes**
- **Some transparent icons had no glass**: with a theme, the launcher draws some icons a little later. If an icon was checked before it was drawn, it came out empty (or with a placeholder) and stayed without glass. Icons that do not look transparent are now checked again up to 3 times (after 0.7, 1.4 and 2.1 s). The first rejected icons are noted in the log with how transparent they are.

### 3.10.25

**Changes**
- **Softer glass on transparent icons**: the lens is narrower and bends less (45 % of the folders' lens, which is set in dp and was too big for a small icon), and the colour separation is very light (20 %). Folders are unchanged.
- **Smaller APK**: the photo used behind the glass previews in the app is now 720×1280 instead of 1125×2000 (337 KB → 107 KB, and about 5 MB less memory when a preview is open).

### 3.10.24

**Fixes**
- **Glass on transparent icons on Kashi's launcher**: there the app icon has no image view inside; it draws its picture itself. The glass now goes in the icon's own background, in the square the launcher gives for the picture (`getIconBounds`), and transparency is measured by drawing the icon into a small image.

### 3.10.23

**Fixes**
- **Glass on transparent icons did not install on Kashi's launcher** (3.10.22): its app icons do not have a public `getIconImageView`. The method is now looked up among the declared ones of the icon's classes, and if there is none, the largest image inside the icon is used. The log says which way was used.

### 3.10.22

**Fixes**
- **Glass on transparent icons never appeared on Kashi's launcher**: there, app icons do not inherit from `ItemIcon` (folders do), so asking for the icon image failed on every icon. The method is now looked up on the icon's own class.

### 3.10.21

**Log**
- **Glass on transparent icons**: the log now says at which step it stops (icons seen, on the home screen or not, backgrounds set, draws, icons analysed and how transparent they are), and describes the first icons (their parents, image and drawable). With the Super26 theme on Kashi's launcher the glass still did not appear and the log did not say why.

### 3.10.20

**Fixes**
- **Glass on transparent icons did not install** on launchers whose icon classes do not override `onAttachedToWindow` (Kashi's launcher): it now hooks the one in `View`, filtered to app icons.

### 3.10.19

**New**
- **Liquid glass behind transparent icons** (off by default: Launcher → *Glass on transparent icons*). With a transparent icon pack (frosted glass icons), each transparent app icon on the home screen gets liquid glass behind it, with the same values as the folders. Only the glass body is drawn (the bent wallpaper), without an extra rim or shine, because the icon pack already has its own. Its shape comes from the icon itself. Opaque icons are left alone and cost nothing. Only on the home screen: not in the dock, the app drawer or inside folders. Applies after restarting the launcher.

### 3.10.18

**Fixes** (from a review of 3.10.12 to 3.10.17 and two reports from a tester)
- **PIN pad: the bottom half of the 0 key could not be pressed with a Key Size above 1.0**: the grid grew downwards past the edge of the keypad, and Android does not deliver touches outside a view's parent. The grid now fits inside the area that receives touches (first it moves up less, then the rows get closer, and only if needed the keys get smaller). This is noted once in the log.
- **Sharp background not working on some phones**: the glass sheet that rises when swiping up blurred the background again behind the keypad (with Xiaomi's blur on phones with advanced textures). With Sharp background on, the sheet's blur now goes away as the keypad appears, and its darkening follows the Darken background setting.
- **Glass clock showing the time from before the screen turned off** for a moment after the always-on display, and stretching the old glass to the width of the new time when the minute changed: the glass is now considered outdated as soon as the text of the stock clock changes, and the stock clock is shown until the new glass is ready. Time zone changes are also covered.
- **Glass clock**: no frame without a clock when coming back from the always-on display; no screen without a clock if HyperOS recreates the clock (for example when changing the clock style); no screen-on fade when the clock pieces cannot be followed; much less work on every System UI frame while the clock is not visible; the glass is now made once the clock stops moving instead of in the middle of the animation.
- **PIN pad without glass if the keypad took more than 3 s to appear** (the 3.10.15 fix had a time limit).

### 3.10.17

**Changes**
- **Glass clock turns into glass in the middle of HyperOS's screen-on animation**, and on both pieces of the clock at the same time. Each piece of the glass (hours, minutes, the front layer…) now moves and stretches with its stock piece, so the glass can appear 150 ms after the screen turns on while the stock clock fades out (300 ms) instead of waiting for the animation to end. If the pieces overlap, the glass follows them as a whole.

### 3.10.16

**Changes**
- **Glass clock keeps HyperOS's screen-on animation**: when the screen turns on, the stock clock plays its stretch animation as usual, and the glass clock fades in over it (250 ms) once it stops moving (at most 1.5 s). Before 3.10.15 this happened only by accident, because the glass was not redrawn in time.

### 3.10.15

**Fixes**
- **Glass clock taking about a second to appear when the screen turns on**: when the phone went to and came back from the always-on display, the clock view was not redrawn, so Android kept its last (empty) picture until the next glass was ready. It is now redrawn as soon as it switches on or off. This was the real cause behind the "not visible 1.5 s after turning on" log lines.
- **Mixed clock when turning the screen off from the lock screen** (some digits white, others glass): same cause. The glass is now removed at once and the stock clock animates to the always-on display on its own.
- **PIN pad without glass until a key was touched** (3.10.12 regression): HyperOS fades the keypad in through a parent view, which does not redraw the keys, and the background capture loop stopped while the keypad was still transparent. It now waits up to 3 s for the keypad to show.

### 3.10.14

**Fixes**
- **Glass clock taking about a second to appear after unlocking with the fingerprint and locking again**: while HyperOS fades and moves the clock during the unlock animation, the phone still counts as locked, so a new glass was made from a half-faded clock. It came out empty or distorted and replaced the good one. The glass is no longer made while the stock clock is almost transparent (it is made when it shows again), and an empty result never replaces the glass that was there.

### 3.10.13

**Fixes**
- **Glass clock not showing for seconds after turning the screen on** (3.10.12 regression): while HyperOS animates the clock, each new glass was thrown away because another one was already on its way, and the stock clock stayed visible. A glass that still shows the right minute is now kept on screen until the new one is ready.

**Log**
- When the window curtain is skipped because HyperOS uses a fade instead of a slide (opening and closing an app very fast), the log now says whether it was an open or a close, the transition type and whether it interrupted another transition.

### 3.10.12

**Fixes** (from a code review of everything since 3.6.0)
- **Window curtain sometimes missing when opening and closing an app very fast**: the curtain was cancelled if HyperOS's first animation frame came more than 250 ms after the transition started, which can happen while the system is busy launching the app. It now waits up to 600 ms. Each reason for skipping the curtain is now logged every time it happens (at most once every 10 s per reason, with a count); before, each reason was logged only once per System UI start, so a missing curtain could not be traced.
- **Control center after closing it right after the brightness slider** (3.10.11 regression): closing it less than 1 s after letting go of a slider was ignored, so the next opening did not start from scratch. A clear drop of the blur after letting go now counts as closing.
- **Lock screen glass sheet never starting** on System UI builds where the touch hook falls back to `ViewGroup`: the first touch was always filtered out, because the shade root was only remembered after a touch had been accepted.
- **Glass clock showing an old time** when the phone locks some time after the screen turns off (delayed lock): the glass was not remade until the screen turned on again. It is now remade as soon as the keyguard locks (Android 13+), and an outdated glass is never shown: the stock clock stays until the new one is ready.
- **PIN pad glass**: the background capture loop also stops when the phone is no longer locked or the keypad is hidden only by transparency, and the capture thread reads the settings at most every 2 s instead of on every capture (up to 30 queries per second to the app).
- **Drawer search bar**: the launcher's tint on the search icons is no longer removed, and the text colors are only changed and restored when the opacity crosses one half. If the drawer edge hook is not active, the search bar gets Xiaomi's blur back instead of being left without glass.

### 3.10.11

**Fixes**
- **Control center shrinking while you drag the brightness slider** (#71, ColorOS opening on): while a slider is dragged, HyperOS removes the background blur so you can see the real screen brightness. The ColorOS opening reads its progress from that blur, so it took it as a close and shrank and hid the rows, the brightness slider included. While a finger is on a slider, and until the blur comes back (or 1 s after lifting it), the opening now stays still. The first touch on a slider is written to the log with its class.

### 3.10.10

**Changes**
- **Drawer search bar uses the control center glass settings**: refraction, refraction width, lens shape (flat iOS 26 lens), color dispersion, saturation, blur and the light edge now come from the "Liquid glass" page of the control center, so both are the same material and change together. The five search bar settings added in 3.10.9 are removed (only the opacity stays). The control center reduces the lens on small pieces; the search bar does not, so its refraction stays visible.

### 3.10.9

**New**
- **Search bar glass settings** (Drawer section): refraction (0–40 dp, default 20), edge width (4–30 dp, default 12), color split (0–0.5, default 0.12), blur (0–15 dp, default 3) and edge light (0–2, default 1).

### 3.10.8

**Changes**
- **Drawer search bar refraction, squircle bevel**: 3.10.7 used a wide, soft bevel that magnified the whole capsule like a magnifying glass. The center now looks normal and all the bending (20 dp) happens in a narrow 12 dp band at the rim, with the same squircle profile as iOS 26 and the control center glass.

### 3.10.7

**Changes**
- **Drawer search bar refraction bends outward**: the glass took the image from just outside the capsule, so the icons looked pulled in and the effect was hard to notice. It now magnifies toward the edge like a lens (what is a bit further in shows at the rim). The displacement is capped at 0.45 of the bevel so the image never folds into streaks.

### 3.10.6

**Changes**
- **Drawer search bar, real glass material**: the capsule was painted with a flat gradient and a stroke, so it did not look like the rest of the glass. It now uses the light pass of the control center glass shader (light edge, Fresnel line, caustic), and the icons that pass under it are bent more at the edge (11 dp instead of 7) and saturated like the control center glass body.

### 3.10.5

**New**
- **Copy only part of the log**: the log page has two new buttons, "Copy launcher" and "Copy System UI", that copy only the `[inicio]` or `[sistema]` lines (with the phone details on top). The full log is often too long to paste in one message and gets cut off.

### 3.10.4

**Fixes**
- **Glass clock at boot**: while HyperOS kept moving the clock, every finished glass was thrown away because a newer one was already queued, and the newer one was thrown away too. When there is no glass yet, the first finished one is now shown right away.

### 3.10.3

**Fixes**
- **Glass clock taking seconds to appear** (measured in the log: each glass took 0.4–2.2 s, and the clock was rebuilt five times in a row after unlocking):
  - The clock thread ran at background priority, so at boot and on unlock it waited behind everything else. It now runs at normal priority.
  - The template was a full-screen 720×1640 image (4.7 MB) created on the main thread for every glass and then scanned whole to find the clock. Only the clock area (plus a margin) is drawn now.
  - The glass was rebuilt every minute (time tick) even with the phone unlocked, when it is not visible: 0.4–1.5 s of CPU per minute for nothing. It is now marked as stale and rebuilt when the phone locks (screen off) or when the clock is shown again.
  - While HyperOS animates the clock (screen on, unlock), every frame asked for a new glass 60 ms later. It now waits 250 ms for the animation to stop.
- **Immersive drawer not reaching the bottom** ("stretched 71 px up and 0 px down"): the stretch was measured on the first draw, while the drawer was still sliding up, so the list looked like it already reached the bottom. It now uses layout positions, which ignore translations.

### 3.10.2

**Fixes**
- **System UI lines missing from "Copy log"**: the app only accepted log lines from callers identified exactly as the launcher or `com.android.systemui`. A system UI running with a system UID (or the control center plugin) was silently dropped, while reading settings still worked. Both are now accepted as `[sistema]`.
- **Lines from the first screen-on after a reboot were lost**: system UI starts before the phone is unlocked, when the app cannot store anything yet. Undelivered lines now wait in a queue (up to 100) and are sent, in order, as soon as the app accepts them. The first line now records the system UI process and its UID.

### 3.10.1

**Changes**
- **Drawer categories no longer hide** when scrolling. The list still goes under them, with the progressive blur.
- **New setting: Search bar opacity** (0 by default). Toward 1 the capsule becomes an increasingly white, iOS-like material, with frosted glass underneath (the lens blur grows with it). From halfway on, the hint text and the magnifier turn dark gray so they stay readable.

**Fixes**
- **Streaks at the screen edges of the drawer**: when blurring next to the screen edge, the last row was repeated outward, so icons cut by the edge were stretched into "comets". Beyond the screen edge the blur now reads transparent.
- **Search bar glass missing**: the lens was set up on the list's first draw. If the search bar had not been found yet, it was never drawn. The bar is now looked up again until it is found.

### 3.10.0

**New**
- **Immersive app drawer** (setting **Immersive drawer**, on by default, Android 13+, `DrawerImmersive`):
  - The app list now reaches the edges of the screen. It no longer stops above the search bar or below the categories: icons scroll under both, and the first and last rows stay where they were (the list padding grows by the same amount).
  - The categories hide when you scroll down and come back when you scroll up or reach the top, like Safari's bar. They move through the animation matrix and transition alpha, which the launcher does not use, and when fully hidden they do not take touches.
  - The launcher's layout is not touched: when it places the list, the list is placed again with its edges stretched. Everything found is written to the log once (list, parents, categories, search bar).
- **Liquid glass floating search bar**: the list draws, under the search bar, the icons passing beneath it, lightly blurred and refracted at the rim (`DrawerEdge.LENS`: whatever is just outside comes in compressed, with a little chromatic aberration), instead of Xiaomi's blur.
- The progressive blur at the list edges now sits at the screen edges (under the search bar and the categories).

### 3.9.1

**Improvements**
- **App drawer list edges**: the progressive blur is now the same one as the top of the HyperSpring app (`TopBlur`): an AGSL Gaussian blur whose radius grows smoothly toward the edge (two passes, 33 samples each), instead of stacked strips. No more steps or lines. Xiaomi's strips stay only for Android 12.

**Fixes**
- **Log**: it now keeps 300 lines and guarantees half of them to each side (launcher and system UI). Before, the many genie lines pushed out the lock screen ones, so the glass clock and glass sheet lines never showed up in "Copy log".

### 3.9.0

**Improvements**
- **HyperOS material (advanced textures) for the progressive blurs**: both now use Xiaomi's own view blur (`MiBlur`, the one behind folders, the control center and the drawer search bar) instead of our own blur, so they match the system design language.
  - **App drawer list edges**: six thin strips per edge with Xiaomi's blur, each a little stronger toward the edge, in the list's overlay (they blur the icons passing underneath and move and hide with the list). This also fixes the thin lines and the glow on white icons. Our own GPU blur stays as a fallback on ROMs without Xiaomi's blur.
  - **Lock screen glass card**: what is uncovered below the card is now a view with Xiaomi's blur, the first child of the shade window (below the clock, notifications and PIN pad), whose top follows the card edge and whose radius grows as you lift. There is no more crossfade between a sharp and a blurred picture, which looked doubled. The blur stays while the PIN pad is shown and fades out when it closes. Our own blur is now only drawn next to the card's rounded corners.
- The log lists which Xiaomi blur methods the ROM offers (looking for a native gradient blur).

### 3.8.9

**Improvements**
- **App drawer list edges**: icons leaving the list at the top or bottom now blur progressively (stronger closer to the edge, like iOS) instead of fading into a dark band. Each edge only appears when there is more to scroll on that side and eases in with the first pixels of scrolling. Drawn on the GPU with three stacked blur layers per edge (`DrawerEdge`, Android 12+). New setting **Blur at the list edges** (0 turns it off).
- Removed the 3.8.8 change that hid the drawer's background dimming, and its setting.

### 3.8.8

**Improvements**
- **Lock screen glass card**: the shadow is gone. The background behind the card is blurred progressively as you swipe up, and it stays blurred while the PIN pad is shown. The edge refraction is softer, with no visible square. Everything on the lock screen (clock, notifications, bottom shortcuts, lock icon and media) now rises with the card.
- **App drawer**: progressive blur without the HyperOS dimming. New setting **Darken the drawer background** (off by default) brings the dimming back.
- **Glass clock diagnostics**: the log now records how long the glass clock takes to appear after you turn the screen on.

### 3.8.7

**Improvements**
- **Glass sheet is now transparent**: through the card you see the real, still wallpaper; only its edge bends what is behind it, more and more as you lift it (full at a quarter of the screen), with chromatic aberration (stronger: ±2 dp) and a light line. The strip blends into the real background inward, with no step. Below the edge, the PIN pad background (dimmed or blurred) is drawn only outside the card, including around its rounded corners.
- **PIN keys**: more bounce (damping 0.5, overshoots ~16%) and the right column arrives ~60 ms before the left one, besides the wave from the centre.

### 3.8.6

**Improvements**
- **Glass sheet rebuilt from scratch**: the whole lock screen (wallpaper included) is now the card that rises with your finger. Before, only a frame moved over a still wallpaper. The card is drawn as the background of the shade window: above the real wallpaper, below the clock and notifications, which still rise 1:1. Its wallpaper is a sharp full-resolution capture taken when you touch the screen (or the lock wallpaper if the capture comes out black).
- **New edge shader (`LockSheet.CARD`)**: the card's own content bends and compresses toward the rim (no mirrored image), with mild chromatic aberration and a thin light line. Below, the background as the PIN pad will leave it (sharp or blurred depending on "Sharp background"), a dim that hands over to the keypad's own, and a shadow across the whole width.
- **Clear state machine** (rest → drag → spring → wait → fade). The system decides the outcome: if HyperOS does not open the PIN pad, the sheet returns down by itself. You can grab the sheet again while it goes down. It no longer appears when closing notifications (it only follows your finger, never the bouncer fraction).
- **PIN keys entrance rebuilt** (new class `cc/PinIntro.java`): it uses the view's animation matrix, a transform nobody else uses, so it no longer fights HyperOS's animation or the iOS grid. The keys burst out of the keypad centre like a wave and overshoot ~10% before settling.
- **Build**: `local-build/maven/build.sh` now stops if javac reports any error (before, it could package half-compiled code and still say OK).

### 3.8.5

**Improvements**
- **Glass sheet on swipe is real liquid glass**: the edge now bends the sharp background instead of a blurred copy (which looked like a ghost), with a neutral tint, the iOS-style curve pinned to the edge and chromatic aberration (colors split at the rim, more in the corners). The whole strip no longer shifts, which doubled the image.
- **Blur grows under the sheet**: as you swipe up, the background goes from sharp to frosted little by little, and the dark veil too (from 12% to 32%).
- **Sheet settles with a spring**: when you let go, the sheet ends with a spring driven by your finger's speed (if it goes back down, it bounces a little), instead of a fixed 280 ms curve.
- **PIN keys rise from the center**: the keys fly out from the middle of the keypad to their place like a wave, and bounce a little on arrival (before they only grew in place).
- **New setting "iOS-style dots and error"** (`telon_pin_dots`, on by default): the dot row jumps a little with each digit; with a wrong code the dots shake from side to side and the system error vibration plays. New class `cc/PinDots.java` (hooks `LockPatternUtils.reportFailedPasswordAttempt` and `append` of the dots view).

### 3.8.4

**Improvements**
- **Glass sheet looks like a real card**: below the sheet you now see the blurred, darkened background (like behind the PIN pad), so the lock screen reads as a card being lifted. Softer, wider shadow under the edge, and the light rim now glows along the bottom and fades up the sides (the two corner dots are gone).

**Fixes**
- **PIN keys pop-in animation**: HyperOS ran its own entrance animation at the same time, so the digits grew huge and then jumped into place. With "Keys pop in with a bounce" on, HyperOS's animation is now replaced by ours (idea from how the HyperiOS module does it; no code from it is used).

### 3.8.3

**Improvements**
- **Glass sheet on the lock screen**: much richer refraction (thicker lens edge with magnification and color dispersion, brighter rim, corner highlights and a soft shadow).
- **Lock-screen clock and date** move up with your finger 1:1 together with the glass sheet (setting "Move the clock with the sheet").
- **PIN keys pop in with a bounce**: they appear with a springy bounce, row by row, when the keypad shows, like iOS (setting "Keys pop in with a bounce").

### 3.8.2

**Security**
- **Settings provider**: it only answers system apps (or the current home app), not any app that knows a package name.
- **Screenshot squeeze**: it only reacts to the screenshot app.
- **Shortcut actions**: pause and restart launcher can no longer be triggered by other apps.
- **Updater**: it refuses an APK whose signature it cannot check, and only downloads from this repository's releases.
- **Invisible tap catcher**: it is removed when the screen turns off.

**Fixes**
- **Control center settings** survive a reboot before the first unlock (#66 follow-up).
- **"Dim the background"** on the PIN pad works now.
- **Glass sheet** no longer gets stuck halfway after a quick tap.
- **"Haptic on resize"** works with the genie off.
- **iOS 27 notifications on HyperOS 4** also leave toward the center.
- **"Key size"** can shrink the classic keypad.
- **Tapping a key during its bounce** no longer makes it jump.
- **Folder resizing logs** show up in Copy log and in Compatibility.
- **Easy-mode glass sliders** are kept in backups.
- **Less work per frame** on the PIN pad.

### 3.8.1

**Improvements**
- **HyperOS 4 folder resizing is back** (Kashi's launcher): stretching a folder by its handle resizes it with a spring that follows your finger, and its icons fly to their new place. It was removed by mistake in 3.2.0. New setting **HyperOS 4 folder resizing** in Folders.

**Fixes**
- **iOS 27 notifications on HyperOS 4** (#41): they now grow from the center of the status bar, where HyperOS 4 puts the clock, instead of from the left.

### 3.8.0

**Improvements**
- **Clearer settings**: every option has a clearer name and description. For example, the home toggle "Control center" is now "Control center glass".
- **Settings in their section**: the shortcut-menu options moved out of the app drawer, and the dock margin moved into Dock.
- **Simpler PIN pad section** (#67): **Size** and **Center on screen** were removed; both are now automatic.

**Fixes**
- **Glass sheet on the lock screen**: it showed no glass after 3.7.9. The refraction is back, fading smoothly inward.

### 3.7.9

**Improvements**
- **Glass PIN pad** (#67): the pressed key follows your finger with iOS-like rubber-band resistance and stretches as a drop towards it.

**Fixes**
- **Glass PIN pad** (#67): PIN keys are easier to hit: touches go to the nearest glass circle, not to the original cell.
- **Glass sheet edge**: the glass sheet no longer shows a hard inner square. The refraction fades smoothly inward and the corners are rounded.

### 3.7.8

**Improvements**
- **Glass sheet when swiping** (lock screen): the glass sheet now follows your finger when you swipe up the lock screen to get to the PIN, instead of only flashing for an instant.
- **Glass PIN pad** (#67): the pressed key stretches like a liquid glass drop towards your finger and wobbles back into place when you let go.
- **Softer touch light** on the glass PIN pad: the light under your finger is gentler.

**Fixes**
- **iOS layout on the glass PIN pad**: the keys sit a little lower and never go under the passcode dots, so the top row can be tapped fully again.

### 3.7.7

**Improvements**
- **Glass sheet when swiping** (lock screen): when you swipe up the lock screen to get to the PIN, its edges carry liquid glass (setting **Glass sheet when swiping**).

**Fixes**
- **iOS grid on the glass PIN pad**: the iOS grid was not applied until you touched a key, so the digits came out together and the glass overlapped.

### 3.7.6

**Improvements**
- **Glass PIN pad** (#67): **iOS layout** setting: the keys are arranged in a 3×4 grid of big circles, with iOS spacing. The effect on nearby keys is now light: the light under your finger reaches the keys next to it (**Light on nearby keys**) instead of pushing them away.

### 3.7.5

**Improvements**
- **Glass PIN pad** (#67): bigger, like iOS: the whole pad grows (keys, digits and spacing; **Pad size**, 1.15 by default) and the glass fills more of each key (90 %). Pressing a key sends a wave to the others: nearby keys move away a little and swell, more the closer they are, and spring back; while you drag a key, its neighbours follow it a bit (**Effect on neighbours**; 0 turns it off).

### 3.7.4

**Improvements**
- **Glass PIN pad** (#67): the same blur as the control center glass; keys now really follow your finger (the touch is read from the key itself, so HyperOS's own press animation no longer swallows it, and moved keys are no longer clipped); the pad can be **centered on the screen** (**Height** moves it up or down); and with an animated wallpaper the glass keeps up, refreshing the background while the pad is on screen (**Background frames**, 30 per second by default; 0 = one capture).

### 3.7.3

**Improvements**
- **Glass PIN pad** (#67), closer to iOS 26: each key is now a glass drop that magnifies and bends the wallpaper across the whole circle, not only at the edge, with a thin bright rim. Keys are a bit bigger by default (80 %). New **Refraction** slider.
- **Clear background** behind the PIN pad (on by default): removes HyperOS's blur behind the keys so the glass has something to bend, like iOS. **Dim background** sets how dark it gets.

### 3.7.2

**Improvements**
- **Glass PIN pad** (#67): the keys are now real liquid glass, like the control center: each circle bends the lock screen wallpaper behind it with the same lens and light rim, and what you see through it moves as you drag the key. Before it was a faint white circle that was hard to see. Idea inspired by the HyperiOS module (by @montfort_1607); no code from it is used.

### 3.7.1

**Improvements**
- **Glass PIN pad** (#67): smaller circles (**Size**, 72 % of the key by default), a light that comes from where your finger touches and is easy to see, and keys that follow your finger while you hold them, with a rubber-band feel, stretching towards it and bouncing back when you let go (**Follow finger**; 0 keeps them still). HyperOS keys don't report the pressed state, so the light never turned on before.

### 3.7.0

**New**
- **Glass PIN pad** (System → Lock screen, off by default, experimental) (#67): the lock screen PIN keys get a frosted glass circle behind them and light up when you press them, fading out slowly when you let go, like iOS. It works with themes (.mtz): nothing of the theme is replaced, the glass goes under each key's own background, so digits and colours stay the theme's. **Light on press** sets how much keys light up.

**Fixes**
- **Settings lost after a reboot** (#66): System UI (and sometimes the launcher) starts before the phone is unlocked for the first time, when HyperSpring can't answer yet. Features you had turned off (the genie, the curtain…) came back on with their default values. Now each process keeps a copy of your settings that can be read before unlocking, and reads them again as soon as you unlock. The genie and the curtain also turn off without restarting if they were started by mistake.
- **Genie on HyperOS 2 launchers** (#58): it didn't install (`getFloatingIcons` missing in launcher 6.01.02). Now it looks for the floating icons another way, or works without them.
- **Volume panel corners** (#59): the glass kept the last real corner radius while the volume pieces change shape, instead of switching to square-ish corners or disappearing for a moment.

## 3.6.0

**New**
- **ColorOS 17-style switch** between the notifications and the control center, part of **ColorOS-style opening**: the row under your finger leads and the rest follow with a delay that grows with distance, then settle with a small bounce. Both panels move together as two pages, without the HyperOS fade. Not tested with the control center liquid glass on.

## 3.5.0

**New**
- **ColorOS-style opening** for the control center and the notifications (off by default): rows appear in a top-to-bottom wave with ColorOS 16 springs, and the background shrinks, blurs and dims. Sliders for stagger, speed, bounce, trapezoid, finger tracking, row drop, background depth, blur and dimming.
- **Tile outline**: with the control center glass off, a thin edge of light goes around the tiles, like ColorOS. **Outline without glass** sets how bright it is (0 turns it off).
- **Tile material**: a list with HyperOS's own materials (Extra thin, Thin, Regular, Thick and Extra thick). Extra thin is the one notifications use. They look the same in light and dark mode.

**Improvements**
- With the control center glass off, the background is no longer captured and tiles are not rebuilt, so opening is smoother.

**Fixes**
- The white fill of glass sliders is clipped to the slider's shape (#55).
- The icon is opaque in the genie with glass icon themes (#56).
- iOS 27 notifications on HyperOS 4 (#41). Not tested on every device.

## 3.4.0

**New**
- **iOS 27 style** for opening and closing apps: the app grows out of its icon with a soft genie (the side near the icon stays a little narrower and catches up), a fast spring with a tiny bounce and a soft shadow around the window, like iOS. Icons at the top and bottom of the screen bend more; icons in the middle bend only slightly. **Strength** sets how much. Interrupting the animation halfway changes direction smoothly. For the blurred background, turn on HyperOS advanced textures.

**Improvements**
- **Faster on 120 Hz and 144 Hz screens**: Auto frames per second now draws at an even rate for your screen (60 at 120 Hz, 72 at 144 Hz, 90 at 90 Hz) instead of up to 90, which stuttered on many phones. Frame timing (ready, stutter) now follows the real refresh rate.
- **Motion blur** is softer by default (0.3).
- **Lock screen glass clock**: sharper background through the glass, smoother refraction on curves, no more small dots of the original colour on big digits, and it no longer queues up work when the screen turns on.

**Removed**
- The **Cup, Fan, Scroll and Card** styles. If you used one of them, iOS 27 is used instead.

## 3.3.0

**New**
- **Liquid glass lock screen clock** (System → Lock screen), like iOS 26: the clock you already use (any style from the HyperOS lock screen editor) turns into glass. The digits bend the wallpaper strongly from their edge inwards and have a thin light line in the wallpaper's colour. The date, day and small texts stay as they are, so they are easy to read. It works with one-row, two-row and column clocks, and follows the clock when it moves or fades. AOD keeps the usual clock.
- Settings with a live preview: **Rim light**, **Refraction width**, **Refraction** and **Colour opacity** (keeps the clock colour you picked in the editor; 0 = clear glass, 1 = solid clock).

## 3.2.0

**New**
- **HyperOS 4 style app drawer** (Launcher → App drawer): while the drawer opens, the home screen moves back and the background blurs little by little with your finger. The blur stays while the drawer is open. **Drawer blur** sets how strong it is (0 uses Xiaomi's). The categories become glass capsules (the selected one in blue), the search bar is a floating glass capsule that comes in with a small bounce, and icons fade out at the top and bottom edges instead of being cut.
- **Clear glass** style: what is behind stays almost sharp, the edge bends it like a dome, and only a thin white line is drawn all around. No veil, no tinted edge, no dark inner line, no gloss and almost no rainbow, like HyperLight.
- **Sliders bend like HyperLight**: the white fill of the volume and brightness sliders also goes through the lens, so it curves strongly at the sides of the tile.
- **Drop-down menus** in the app for list settings (glass quality, frames per second, light parallel animation, Squeeze colour, Gemini colours).

**Improvements**
- **Control center glass** no longer captures the notification shade behind it.
- **Glass like HyperLight**: the rainbow is 40 % along the whole edge and full only in the corners; the white line is thinner on small buttons; tall tiles (like volume) can bend much more (the lens now reaches half the short side, and the refraction sliders go up to 80 / 60).
- **Folder glass**: the glow no longer stays on in a corner after a long press, and the background no longer jumps in scale when the menu appears.
- **Long-press menu** is full glass, like folders.
- **Widget stack**: dragging down follows your finger more, switches sooner and bounces out.
- **Notification glass** uses less GPU.

**Fixes**
- **Export settings** could create an empty file (0 bytes) with some file managers. Now it retries another way, and if it still fails it deletes the empty file and tells you.
- A black dot or line could appear in the glass.

**Removed**
- The zoom when entering the home screen after unlocking.

## 3.1.4

**Faster on mid-range phones**
- **Control center glass** kept System UI working on every frame (about 10 ms each, 90 times a second), even with the control center closed. That slowed down the whole phone, also app animations. Now it only works while the glass is on screen.
- **Folder glass** had the same problem in the launcher.

**New**
- **Liquid glass page** (System → Glass): one place for the glass of the control center, volume and notifications. **Easy** mode has a few sliders and the styles, **Advanced** shows every setting. The preview has a flower photo or a grid behind it, so you can see the refraction.
- **Quality and smoothness** (Glass page): glass resolution and frames per second, to make it lighter on modest phones.
- **iOS 27 notifications** (Curtain → iOS 27 notifications): pop-up notifications start small next to the clock, drop down growing and settle with a spring. When they leave they arc back to the clock. The floating notification gets a liquid glass background.
- **Light parallel animation** (Opening and closing apps): if you open another app while one is closing, the closing one flies to its icon as a plain rectangle in the icon's colour instead of a second genie. 0 off, 1 auto (only when the phone is lagging), 2 always.
- **iOS 27** glass style.

**Fixes**
- **Glass quality**: colours keep their hue when saturated, smoother edge without steps, no banding, no thin seam at the rim.
- **Notification glass** no longer turns whiter the longer it is on screen, and no longer shows the notification (or the control center) inside its own background. The animation waits for the background, with a time limit.
- **Push icons**: icons are no longer pushed towards an empty spot when the app's icon is on another page, the app goes to the dynamic island or comes back in landscape. In those cases they go back at once, without the wave.
- **Tapping another app while one closes** no longer reopens the app that was closing.

## 3.1.3

**Fixes**
- **Reopening an app while it closes**: tapping its icon during the closing animation now reopens it more reliably. It no longer depends on the genie still running, and at the very end of the animation (when HyperOS has already forgotten which icon it was) the icon under your finger opens.
- **Push icons** (#28): icons no longer stay out of place when you open, close and reopen apps very quickly. HyperSpring now only removes the offset it added itself, so another animation that was moving the icons at the same time is left alone.

**New**
- **Wave** (Push icons → Wave): the icons move one after another depending on how far they are from the app, like a wave, and settle with a small bounce. 0 moves them all at once, as before.

## 3.1.2

**Changes**
- **HyperOS style** is now the real HyperOS animation, drawn by HyperOS itself (live window, its own icon, corners and fades). Speed and bounce still change its springs, and Push icons works with it. Motion blur and the genie quality settings are hidden for this style, since they only apply when HyperSpring draws the animation.

## 3.1.1

**New**
- **HyperOS style** (Opening and closing apps → Style): the system animation as it is, with no tilt or dimming, but with the motion blur, speed and bounce you set in HyperSpring.

**Fixes**
- **Push icons**: the icon of the app you open or close no longer moves away. It was being pushed too, so the window closed onto an empty spot.

## 3.1.0

**New genie styles** (Opening and closing apps → Style)
- **Fan**: the two icon corners on the side nearest the edge go straight to the screen corners, and the other two follow towards the other side.
- **Scroll**: the app comes out rolled up, goes to the nearest edge and unrolls to the other one, with 3D light and shadow. Its spring runs a bit slower so you can see it unroll.
- **Card**: the window spins out in 3D like a card, fast at first and slowing down as it arrives. Its back shows the app icon.

**New**
- **Push icons**: when an app opens, the other icons on the page and the dock move gently away from it, in step with the window; when it closes they come back. Works with any style, also with the genie off. If the animation is cut short (going home from recents…) they slide back on their own.
- **Motion blur** now works in every style, not only Depth.
- **Glass dock margin** (Folders): how far the glass dock bar reaches around the icons.

**Fixed**
- Glass dock: the bar now hugs the dock icons instead of filling the whole dock area, so it follows Kashi's dock (#23).
- Swiping into recents in the middle of the close gesture: the genie shape now fades over the recents card instead of jumping to a rectangle (#22).
- HyperOS 4 / Android 17: the genie looks for the screen capture API where Android 17 moved it, and the curtain hooks every version of the system animation step. If something is still missing, the log lists what this Android has (#21). Not tested on a HyperOS 4 phone yet.

## 3.0.2

**Fixed**
- Control center on HyperOS 2 (Android 15) without Kashi's control center mod: the round toggle buttons and the brightness and volume sliders had no glass, because their internal fields have other names there. HyperSpring now finds them on both versions. If a slider still can't be found, the log lists what it has, to fix it for good.

## 3.0.1

**Smoother folder resizing** (Kashi's launcher)
- When you let go, the folder keeps the speed it had and glides to its size with the same spring, instead of stopping dead and starting a new animation. Icons and folder move in the same frame.
- Nothing is redrawn while your finger is still, and far fewer objects are created per frame.
- The folder card is drawn at its real size, like HyperOS 4, instead of stretching the real background: corners and glass rim stay round, and the background no longer vanishes for a moment at every size change or turns dark while you pull.
- Icons stay glued to the card while it stretches and arrive one after another when they change place. Their appearing animation is much lighter (about 25 % less time per frame on a Redmi 14C).
- The glass rim lights up next to the corner you drag.
- A quick flick when you let go picks the size you were heading to.
- A soft tick when you hit the biggest or smallest size.

**New**
- **Haptic on resize** (Folders): strength of the tick each time a folder jumps to another size. 0 turns it off.
- Download and star counters in the README.

**Changed**
- Without advanced textures, folders show MIUI's plain grey background with no glass rim, also while resizing.

**Fixed**
- Dragging again right after letting go could leave a layer of icons stuck on screen with the real icons hidden.
- If the launcher went to the background mid-resize, the icons could stay hidden, or folders could stop resizing until a restart.
- Folders lost their rounded corners after resizing.
- Folder glass: the wallpaper is read and blurred in the background (changing a setting from the app no longer stutters the launcher), the shader only gets the values that change each frame, and the touch glow no longer stays on after dragging an icon.

## 3.0.0

**Important: tick the new scope.** HyperSpring can now hook **POCO Launcher**. On a POCO phone, open LSPosed → HyperSpring and tick **POCO Launcher** (`com.mi.android.globallauncher`), then restart it. LSPosed does not tick new scopes when you update.

**New**
- **POCO Launcher support** (`com.mi.android.globallauncher`). It is Xiaomi's own launcher inside, with the same internal classes, so the genie, the springs, the bending recents, glass folders, the shortcut menu, sinking icons and the wallpaper zoom work the same. Kashi's widget stack and folder resize are not available there (POCO Launcher has neither). Based on the analysis in the community fork by ToolDroidYT ([ToolDroidYT/hyperspring](https://github.com/ToolDroidYT/hyperspring)), credited in NOTICE.
- The app finds which launcher your phone uses: **About → Compatibility**, the bug report and **Restart launcher** now work with POCO Launcher too (it showed "Launcher null" before).

**Changed**
- **Only one APK now, for Vector 2.2** (or another framework with libxposed API 101+). The legacy APK for old LSPosed builds (API 93) is gone; the last one is 2.13.1.
- **Phones that aren't Xiaomi, Redmi or POCO get a clear notice** on the home page: HyperSpring can't work on other brands.
- **Report a bug** asks you to write what happens first, fills in the title and adds the end of the log by itself. It doesn't open GitHub on unsupported phones or while the module isn't active, and explains why instead.

## 2.13.1

**New**
- **Frames per second** (Opening and closing apps): Auto, 30, 60, 90, 120, 144 or 185. It caps the genie and the curtain. Auto follows the screen up to 90.

**Fixed**
- 2.13.0 capped the genie and the curtain at 60 fps on every phone, including 90 Hz ones that ran fine. Now Auto allows up to 90.

## 2.13.0

**Important: new signature.** From this version the APKs are signed with the project's own private key (until 2.12.x they used a public debug key). Android won't install it over 2.12.x or older: export your settings (**Save or share settings**), uninstall, install 2.13.0 and load them back. The in-app updater detects it and explains the steps.

**New**
- **Stacked widgets like HyperOS 4.** Rebuilt from the HyperOS 4 launcher's own springs and numbers:
  - **Free drag** in any direction with a rubber band that gets harder the further you pull (sideways it follows less).
  - **Pull down** to bring the next widget: it rises from the back, and when you let go it drops in front with a small bounce that keeps your finger's speed.
  - **Fanned deck at rest:** the two widgets behind peek out blurred, one tilted to each side, like cards.
- **Find a setting:** search every launcher and system setting from one place.
- **App icon shortcuts:** pause/resume, restart launcher and "How is my phone doing?".
- **Report a bug** button: copies the log and opens a GitHub issue with the template filled in.
- **Compatibility card** shows which launcher effects hooked and which failed.
- Save/share settings in two rows: a file, or a short **HS1:** code you can paste on Telegram or Reddit (no phone data, no app list).

**Faster**
- Genie and curtain capped at **60 fps**: on 90/120 Hz phones they no longer drop frames trying to keep up.
- Lighter control center glass: the edge refraction is only computed near the edge.
- Control center and folder glass reuse their per-frame work instead of recomputing it.
- First genie close after restarting the launcher draws its first frame in ~10 ms (was ~350 ms).

**Removed**
- The **Ice** style (saved as Ice → Cup), glass notifications and the control center page focus.
- Automatic import of settings from 1.0.x and from the legacy APK: export and import them instead.

## 2.12.2

**Fixed**
- **Glass notifications ran at a low frame rate.** The cards used the control center's liquid-glass shader on every pixel, on every frame of a scroll, which is too much for a mid-range GPU. They are now dark frosted glass: the blurred background is darkened once per capture, and each card just shows its piece of it (one texture read per pixel) with a soft light rim. No edge refraction on notifications any more; the control center keeps it.

## 2.12.1

**Fixed**
- **Glass notifications stuttered while scrolling.** Since 2.12.0 the glass follows each card as it moves, so every card is repainted on every frame of a scroll, and that showed three costs that added up:
  - Each card sent about 30 values to its shader on every repaint. Now each card keeps its own shader with everything already set, and only its position is updated.
  - The rainbow in the corners made the shader read the background 7 times per pixel over the whole card. Notifications no longer have it (3 reads): on a card with text it was barely visible.
  - HyperOS kept computing its own blur under each card, hidden under our glass, which is opaque. Now it is switched off on each card once the glass is fully visible.
- A new background capture is taken only if the shade has been still for 2.5 s (it was 1.2 s): pausing in the middle of a scroll no longer triggers one.

## 2.12.0

**Fixed**
- **Glass notifications: the glass no longer stays still when you move the cards.** Scrolling the list or swiping a notification away, the glass kept showing the piece of background from where the card was before, like a photo stuck on it. Android moves the cards without repainting them; now the glass is repainted whenever a card moves.

**New**
- **Focus when switching between notifications and the control center**, ColorOS-style: the page that comes in arrives slightly larger and blurred and settles sharp; the one that leaves shrinks a little and blurs. It follows your finger (it is tied to how far the control center is open). Strength in **System → Background → Focus when opening** (0 turns it off).
- **Glass styles** (System → Glass styles): **Liquid** (the default), **Clear**, **Smoked**, **Frosted** and **Prism**, one tap each. They change the glass of the control center, notifications, folders and shortcut menu.
- **System modes** (Home → System modes): **HyperOS 4**, **iOS 26** and **iOS 27**. Each sets the open/close style, the bounces and the type of glass at once. They are approximations made with the existing settings.
- **Glass dock (beta).** The row of icons at the bottom of the home screen becomes a floating liquid-glass bar, with the folders' glass. Off by default: **Home → Glass dock**, then restart the launcher.
- **Unlock zoom.** When you unlock, the home screen comes in slightly larger and settles to its size, in one piece. Off by default: **Launcher → Opening and closing apps → Unlock zoom**.
- **Automatic resolution.** If three animations in a row stutter, the genie lowers its resolution by 10 % on its own (down to 50 %) and says so in the log. It goes back to yours when you touch a setting or restart the launcher.
- **"How is my phone doing?"** (Home → Actions): reads the last animations from the log and tells you the average frame rate, how many frames hitched, and whether the Performance preset is worth applying (with a button to apply it).
- **Apps without genie also skip the curtain:** the same list now applies to the System UI curtain.
- **A tick when a folder snaps to another size** while you resize it (Kashi's launcher), if vibration is not set to 0.

## 2.11.0

**New**
- **Feature wheel on Home.** The features are no longer a grid of buttons: they sit on a drum that spins vertically, like the iOS time picker but with cards, and wraps around. The card in the middle is sharp, inside a soft frame; the others tilt back, shrink, fade and blur as they move away, and melt into the page at the top and bottom. Drag it, flick it (it keeps spinning and slows down) and a spring settles it on the nearest card, with a tick as each one passes. Tap the middle card to switch it on or off; tap another one to bring it to the middle. What the middle feature does is always written underneath.
- **Automatic pause** (System → Automatic pause). HyperSpring pauses itself, like the quick settings tile, and resumes on its own: **when the phone is hot** (the system reports severe heat), **in games** (while Game Turbo is boosting one) and, if you turn it on, **with battery saver**. It listens to the system's own notices, so it costs nothing while animating. The log says when and why it pauses.

## 2.10.1

**New**
- **Glass notifications (beta).** Notification cards, in the shade, on the lock screen and when they pop up (heads-up), are liquid glass: what is behind them, blurred and darkened so the text reads well, bent inwards at the edge, with a soft light rim. It is painted as the card's background, under the text and icons. A new **Darkness** slider (System → Glass notifications) sets how dark it is. All cards share one capture of the background, taken when the shade opens or a notification pops up (not one per card, nor one per frame); until it arrives you see the HyperOS background, and the glass fades in. The glass follows each card's real height and corners while it expands or collapses, and the smaller inner corners of grouped notifications. It uses the control center's **Refraction** and **Edge** sliders, with softer rainbow and rim. Off by default while it is being tested: turn it on in **Home → Glass notifications** and restart System UI. If anything fails, it switches itself off and notes it in the log.

Also a full review of the code, looking for anything that could fail. Nothing changes in how the animations look.

**Fixed**
- **Privacy: other apps can no longer read your settings.** The settings provider had to be open to the launcher and System UI, but any installed app could read it too, including the log and the list of apps without genie (which reveals which apps you have). Now only the launcher, System UI, its plugin, the screenshot app and HyperSpring itself can read it, checked by the caller's user ID (which apps can't fake). Only HyperSpring can clear the log.
- **The genie and the curtain recover from an OpenGL error.** If preparing OpenGL failed halfway (for example a shader that one phone's driver doesn't compile), it stayed half-built and every following animation failed the same way until a launcher or System UI restart. Now it is undone and tried again from scratch.
- **Memory leak in glass folders and the shortcut menu.** Each folder (and each shortcut menu) kept a reference to itself, so none were ever freed, and deleted folders stayed hooked to the launcher window, checked on every frame. Folder glass also kept working if a folder left the window and came back.
- **Fewer system calls while folders animate.** Every layout of every folder asked the system which wallpaper is set, on the main thread. Now at most every 2 seconds (and right away after changing a setting).
- **Folder resize no longer keeps the screen ticking** if the launcher went to the background in the middle of a resize (Kashi's launcher).
- **Updates:** a download cut off halfway is reported as incomplete instead of handing a broken APK to the installer.
- **Importing settings** no longer garbles accented letters that fell between two read chunks.
- **No more endless root requests:** the one-time import of 1.0.x settings asked for root every time the app started if root was denied or missing. Now it tries three times at most.
- The log thread is created like every other module thread (never pinned to the big cores), and only once.

**Faster**
- **Hooks that have nothing to do cost (almost) nothing.** Some hooked methods run thousands of times per second: the background of every System UI view (notifications, status bar, quick settings) on every frame, every frame of every system transition, every frame of every window MIUI animates. Each call used to build several objects even when HyperSpring had nothing to do. Now a quick check comes first and, if there is nothing to do (no glass on that view, no curtain or genie running), the original method runs straight away. Less work for the main thread of System UI and the launcher, and less garbage to collect, which means fewer small hitches.
- System UI: calls to original methods (control center glass) reuse a prepared invoker instead of asking for a new one on each call (libxposed API 102).
- The curtain reads the window matrix without creating a new array on every frame.

**New**
- **Automatic build on GitHub.** Every push and pull request is compiled with the same script as the releases (shaders checked included), and both APKs are attached to the run. Released APKs are still signed separately.

## 2.9.1

**Important: tick the Screenshot scope.** The squeezing screenshot needs HyperSpring in a third LSPosed scope, **Screenshot** (`com.miui.screenshot`), since 2.7.1. LSPosed does not tick new scopes when you update, so it is probably missing: open LSPosed → HyperSpring and tick it. No reboot needed.

**New**
- **A notice when the Screenshot scope is missing.** Without it, MIUI's frozen preview covers the frame and the screen shrinks 0.6 s late, so you only saw the last frames of the squeeze. Home and the screenshot page now say so, and it goes away after the first screenshot with the scope ticked. It doesn't show after a reboot if the scope is fine.
- **About → Compatibility** lists the screenshot app with its Active / Not loaded state.


## 2.9.0

**New**
- **Gemini has its own page** in **System → Gemini**, so the assistant squeeze no longer shares everything with the screenshot:
  - **Squeeze when calling Gemini** (the switch, moved here from the screenshot page).
  - **Size** and **Speed** of its own (by default 75 % and a calmer 0.55).
  - **Light intensity** (0 leaves only the frame), **Colour spin** (seconds per turn, 0 = still) and **Colours**: Gemini's blue, violet and pink, **Monet** (your wallpaper's accents, now the default) or rainbow.
  - The **Frame** and its colour stay on the screenshot page and apply to both.

**Fixed**
- **Smoother Gemini light.** It was drawn with a clip and six big outlines that the CPU had to rebuild on every frame, which stuttered on slower phones. It is now one GPU shader pass per frame (Android 13+); older Android versions get a simpler fill.

## 2.8.0

**New**
- **Squeeze for Gemini, with light.** Calling the assistant (power button, assistant key or corner swipe) shrinks the screen like on Pixel phones, and a blue, violet and pink light comes out of the phone's edges and fills the frame around it, its colors turning slowly. It fades as the screen comes back. It runs a bit slower than the screenshot squeeze. It is on by default: **Squeezing screenshot → Also when calling Gemini**. Needs a System UI restart.

**Fixed**
- **Screenshots no longer come out shrunk with the brown frame.** MIUI announces the screenshot *before* taking it, and the screen started shrinking at that moment. Now the screenshot app tells System UI once it has the image, and only then the screen shrinks. If the screenshot app is not in HyperSpring's LSPosed scope, it falls back to a short delay.

## 2.7.1

**Fixed**
- **Control center: no more "circle inside the tile"** in the expanded connectivity panel of Kashi's iOS Control Center. The mod changes each tile's corner radius right after laying it out, on every frame of the expand animation, and the glass kept the radius from one frame earlier (the growing circle). The glass now re-reads the radius before every frame.
- **Text no longer runs sharp over the clock** on the Launcher, System and About tabs and on subpages: the blur under the status bar only refreshed on Home.
- **Setting descriptions show two lines** instead of one cut-off line (tap the row to read it all, as before). Much easier to read with large system text.

**Changed**
- **Same names everywhere:** the Recents and Screenshot pages are now called **Bending recents** and **Squeezing screenshot**, like their Home tiles.
- **Widget stack in the Launcher tab**, as a switch (it has no settings of its own, so it had no page there).
- **Presets show which one is in use.**
- **About:** the Active / Not loaded states are a dot and a word, like the pill on Home, instead of coral buttons that looked tappable. The scrolling band no longer repeats "HyperSpring" right under the title, and keeps its size with large system text.
- Shorter intros on the Launcher and System tabs; the "tested with" details stay in About.
- New icons for **Language** (a globe) and **Replay the tour** (play), so no icon means two things. TalkBack now reads the Home tiles as on/off switches, and long-press as "see what it does".

**New**
- **Living background on the four main tabs:** two very soft coral lights drift across the dot grid, lighting the dots they pass. It costs two small circles per frame, stops when the page is off screen, and stays still when animations are off. Subpages keep the plain grid.
- **Better icon gestures:** squash and stretch now bend only the shape, so the stroke keeps the same thickness; the gestures run long enough to settle without a final jump; the tile no longer bounces hard on top of the icon's own gesture; the shield draws a check mark.

## 2.7.0

**New**
- **Springy shortcut menu.** Long-press an icon and its menu pops out of it with a bounce instead of the stiff HyperOS spring, and gets a liquid-glass edge that bends the wallpaper, with a highlight on top. The inside keeps the HyperOS blur, so you still see what is behind it. It is a new feature (Home → Shortcut menu, needs a launcher restart) with its own page in Launcher → Shortcut menu:
  - **Bounce** (0–1): how far the menu overshoots before settling. 0 is the HyperOS behaviour.
  - **Liquid glass** on or off. It uses the folders' glass sliders and needs a static wallpaper.
- **Quick settings tile.** Pause HyperSpring with one tap from the panel: apps open and close with the HyperOS animation, the curtain and bending recents stop, right away and without restarting anything. The glass stays. Tap again to resume; long-press opens the app. Home shows a notice with a **Resume** button while paused, and **Home → Quick settings tile** adds the tile for you (Android 13+).
- **Android animation speed** in **System → Android**: the three animation scales from developer options (0.5× to 1.5×) in one menu, without enabling developer options. Needs root. Long-press resets it to 1×.
- **New liquid-glass tab bar**, in the style of the IG Glass module by maciasdxv (rewritten here, not copied):
  - The capsule reads what is under it at a third of the resolution, blurs and saturates it a little and bends it along the whole edge (Kyant0's lens, with some depth and a rainbow in the corners), under a dark tint, a hairline edge and a diagonal light on the rim.
  - Touching it, the bar swells a little, follows your finger a few dp with rubber resistance and stretches towards it, with a soft light under your finger.
  - The selection pill moves on real springs: it lifts (grows a bit) while it travels and stretches with speed. Drag it from tab to tab, with a tick on each one; past 30 % of the way it changes tab.
  - Scrolling down a page shrinks the bar (86 %) and lowers it a bit; scrolling up, reaching the top or touching it brings it back.
- **Animated feature icons.** Turning a feature on, its icon plays its own little gesture: the genie star spins and sparkles, the recents card bends, the widget stack shuffles, the folder bounces like jelly, the drop falls and splashes, the shortcut menu pops out of its corner, the curtain closes and opens, the control-center sliders slide. The tab icons use the same gestures.
- **Share my settings** in **About**: a short `HS1:` code you can paste into Telegram or Reddit. It carries only the settings: no phone data and no list of apps without genie (that would reveal which apps you have). **Paste shared settings** reads the code from the clipboard and asks before applying it; your own list of apps without genie is kept.

**Changed**
- The log says "HyperSpring paused" instead of "app excluded by the user" when the genie is skipped because of the pause.

## 2.6.0

**New: redesigned app**
- **Black with a single accent.** Pure black background with a faint dot grid, cards that stand out by a thin light rim, and coral as the only color, used just for what is on and for the main action. No more gradients anywhere in the app.
- **Compact home.** The features are now low two-column tiles (icon, name) instead of big cards. Tap to switch one on or off: the color opens as a circle from your finger and a small wave runs through the other tiles. Long-press to read what it does, in a box under the grid.
- **Tighter rows and cards** everywhere: smaller paddings, corners and text.
- **Big titles that come in letter by letter**, rising from below with a slight twist.
- **Pinned top bar.** When you scroll, the big title fades away and the page name stays at the top in small type, over a black bar (with the back button on subpages).
- **Cards react to scrolling.** They come up tilted back and straighten as they enter the screen, and sink slightly as they leave at the top.
- **Opening a section:** the row you tap grows into the new page while its content comes out of it.
- **Sliders fill up** when a page opens, and their numbers roll like an odometer while you drag.
- **Elastic tab pill:** in the bottom bar, the selection stretches towards the new tab and then catches up with a bounce.
- **Switches stretch** as the knob travels.
- **Status texts decode** (Check for updates) instead of just changing.
- **About:** big scrolling band with the app's words that speeds up with your scroll, and the dot grid lights up in coral under your finger (also on the welcome screen).
- Section headers draw a short coral line as they appear.

**Changed**
- Lighter on the GPU: the animated background that redrew the whole screen every frame is gone; the new effects only move what is on screen and only while needed.

## 2.5.0

**New**
- **Liquid glass sliders** in Desktop → Folders, applied right away without restarting the launcher:
  - **Glass quality** (25–100 %): how sharp the background seen through the glass is. Lower uses less memory.
  - **Edge thickness** (0–40 dp): width of the liquid-glass lens along the edge. 0 leaves only the thin rim.
  - **Refraction** (0–60 dp): how much the lens bends the background inwards.
  - **Color dispersion** (0–3): the rainbow split in the corners.
  - **Edge shine** (0–0.3): light the lens edge catches from the top left.
- **Touch glow on folders.** Touch a folder (or an app inside a large folder) and a soft light appears under your finger, follows it, and the rim lights up near it. It switches on quickly and fades out slowly when you lift your finger. Its strength has its own slider (**Touch glow**, 0 turns it off). It never takes the touch from the launcher.

## 2.2.0

**New**
- **Liquid glass folders on the home screen.** Folders now use the same lens as the control center: near the edge the wallpaper bends inwards like thick glass, with a hint of rainbow in the corners and a brighter lens highlight. Small folders get a proportionally smaller lens so the middle stays clear. Needs Android 13+ and a static wallpaper, as before.
- **Home as a bento grid.** A status pill on top (whether the module is active in the launcher and System UI), then the features as glass tiles: a wide one for the genie and two columns for the rest. Tap a tile to switch it, long-press to flip it and read what it does. Icons light up with a little pop when switched on.
- **Liquid-glass tab change.** Switching tabs, the new page grows from the tab you tapped behind a refracting glass rim that pushes the old page away.
- **Subpages open like HyperOS setup.** The old page dissolves (blur and fade), a soft light circle opens where you tapped, and the new page's cards come out of that circle and slide into place while they focus, one after another.
- **Hold to restart.** The launcher and System UI restart rows fill up while you hold them, so a stray tap can't restart anything.
- **Sharper top blur** (twice the samples).

**Changed**
- Colors back to coral, with flat coral accents instead of multi-hue gradients. App icon and logo redrawn flat coral.
- Switches use the Android 14 toggle haptics.

**Fixed**
- Icons and the floating logo no longer get cut off when they bounce or reach the top.
- Welcome screen: the text no longer slides under the logo when you scroll.

## 2.1.0

**New**
- **Depth style for opening and closing apps.** The normal HyperOS animation, but the window behaves like a rigid sheet with physics that tilts back, seen in real perspective. A genie that rotates instead of deforming.
  - The top leans away and the bottom towards you, turning around its middle, so its overall size never pulses. Opening, it starts with a very slight tilt that straightens as the app fills the screen. Closing, it bends clearly as soon as it leaves full screen, more the harder you swipe, and lands flat on the icon. The bottom edge never grows past the screen.
  - The tilt runs on a spring with weight: it lags a little when the window starts moving and straightens up with a tiny overshoot.
  - Real motion blur along the way each part moves (a zoom when it grows), fading out before it settles, so it always lands sharp.
  - The background blur is left to HyperOS; the home screen only dims very slightly.
  - Strength sets the tilt and the blur.
- **Style picker as a pull-down menu.** Instead of a 0–3 slider, Style shows the name of the current animation. Tap it and a menu springs open from the button, like in HyperOS 4 or iOS, with each style and a line on what it does.
- **Updates from inside the app.**
  - HyperSpring checks GitHub for a new release when you open it, at most every 6 hours. You can turn that off, or check by hand, in About → Settings.
  - When there is one, a notice appears on Home and a sheet slides up. The logo pulses, the version number rolls over to the new one and the changes appear one by one.
  - "Download and install" turns into a progress bar, then opens Android's installer. It downloads the same APK you have (`HyperSpring.apk` or `HyperSpring-legacy.apk`).
  - As the version rolls over, a burst of coral, pink and mauve sparks and confetti flies out of the logo and drifts down.
  - After updating, a "What's new" sheet shows the changes once.
  - The app now asks for internet access (only to reach GitHub) and for permission to hand the update to the installer, which always asks you to confirm.
- **Apps without genie** in Desktop → Opening and closing apps. Pick apps (games, the camera, video apps…) and they open and close with the normal HyperOS animation. There is a search box, the picked apps come first, and it applies right away without restarting the launcher. It's included when you export and import settings.
- **Visual spring editor** in Desktop → Opening and closing apps. A graph draws the opening curve with your Speed and Bounce, and a tiny phone next to it opens and closes a window with that same spring while a dot runs along the curve. It shows how much the window overshoots and when it settles. Speed and Bounce now sit right under the graph, and the curve morphs as you drag them.
- **Predictive back in the app (Android 14+).** While you swipe back from the edge, the page follows your finger: it shrinks, its corners round off and the previous page comes forward behind it. Let go and it springs away; change your mind and it springs back. The update sheet sinks a little with your finger too.
- **Animated welcome.** The first time the app opens, a coral drop falls, bounces and turns into the icon, which rises to its place. The name comes in white, blurred with its letters spread out and closes up into focus, and three highlights appear one by one. Behind it, soft coral, pink and mauve light drifts across a dark background.
- **Guided setup** in four more steps. Each one has a line icon on a coral tile, a big title and its pieces coming in one after another. Dots at the bottom stretch like a drop when you change step.
  - Going from the welcome to the first step, the welcome shrinks into a rounded card and fades while the step zooms in, like HyperCeiler. Between the other steps, pages slide in with a spring.
  - **Checkup:** whether the module is loaded in the launcher and System UI, and root access (asks for it).
  - **Style:** the presets, each with a tiny window that opens and closes with that preset's speed and bounce. "Keep my settings" is the default, so nothing changes unless you pick one.
  - **Features:** the same switches as on Home.
  - **All set:** offers to restart the launcher and System UI.
  - It can be replayed from About → Settings → Replay the tour.
- **Redesigned app with a fixed dark theme:** the coral of the icon as the main colour, with soft pink and mauve. It looks the same on every phone, whatever the wallpaper.
  - **Real liquid glass in switches and sliders.** While you hold it, the white knob turns into a clear drop that refracts the track: it magnifies the middle and bends it at the edge, with the same lens as the tab bar (Android 13+). Sliders also stretch with the speed of your finger.
  - **No colour fringes** on the app's glass: the tab bar, its bubble, switches and sliders. The control center glass is unchanged.
  - **Backgrounds:** About has soft coral, pink and mauve light that wanders across the whole screen, behind an opaque logo. The other pages have fine coral contour lines that flow endlessly, instead of the dot network.
  - **Progressive blur under the status bar:** content scrolling up blurs more and more, with no hard edge.
  - Row icons are coral on matching soft tiles, all alike, and group headers are coral. Cards are slightly see-through.
  - Cards and rows come in one after another. Big titles drift and fade as you scroll, and deeper pages push the previous one back.
  - Everything follows the system animation scale and stops when animations are turned off.

**Changes**
- The names of the old modules this app replaced are gone from the app and the docs. Log lines now start with `HyperSpring UI:` and `HyperSpring CC:`.

**Roadmap:** new "Planned" section (glass dock, glass notifications, predictive back with physics, exclusion list, automatic pause and more).

## 2.0.0

A major version because the way the module loads has changed: it now uses the modern Xposed API. It includes everything from 1.1.0-beta1.

**Which APK to install**
- `HyperSpring.apk`: for Vector 2.x and other current frameworks (libxposed API 101 or newer).
- `HyperSpring-legacy.apk`: for older LSPosed builds (classic API 93).
- Both install over 1.0.x and keep your settings. With `HyperSpring.apk` the old settings are imported the first time it runs; that import needs root.
- After updating, restart the launcher and System UI from the app (or reboot).

**New**
- **libxposed API 102.** The module loads through the modern Xposed API where the framework supports it. The animations themselves are unchanged, and frame counts are the same with both APIs.
- **Presets.** Smooth, iOS-like, Fast and Performance, one tap each (Home → Presets). A preset only changes the shape, speed and quality settings of the animations: it doesn't switch features on or off, and it leaves the glass look and the frame rate alone.
- **Export and import settings** (About → Settings). The file is plain JSON and also records the module version, the phone and the API in use, so it is handy to attach to a bug report. Importing only accepts settings the module knows, within their valid range.
- **The compatibility card shows which API loaded the module** in the launcher and in System UI.

**Fixes**
- **Sliders now reach the launcher right away.** Android was dropping the "settings changed" message on its way to the launcher, so launcher values only applied after restarting it.
- **Folder hooks on Kashi's launcher.** One launcher class could not be inspected because of a method that refers to a class missing from the APK, so its folder-resize hook was never installed and an error was logged on every start. The module now reads that class without tripping on the broken method.

**Roadmap:** rewritten. Effects that few people would keep on (gyroscope parallax, wallpaper ripple, unlock cascade, rubber-band sliders, elastic overscroll in every app) are dropped, with the reasons. Hot reload is next.

**Tested on a Redmi 14C** (HyperOS 3, Android 16, Vector 2.2) with both APKs.

## 1.1.0-beta1

**libxposed API 102**
- **The module now loads through the modern Xposed API** (libxposed 102) on frameworks that support it, such as Vector 2.x. Every hook goes through a small facade of our own (`xp/`) with two engines behind it: libxposed (`ModernEngine`) and classic Xposed 93 (`LegacyEngine`). The animations themselves are unchanged.
- **Two APKs per release, same code:**
  - `HyperSpring.apk`: libxposed (needs API 101 or newer; written for 102). Use this one on Vector and other current frameworks.
  - `HyperSpring-legacy.apk`: classic API 93 only, for older LSPosed builds. Those only know the retired API 100 and would fail to load the other APK.
- **Your settings come along.** With the classic API, LSPosed kept the app's settings in a folder of its own; with libxposed they live in the app's normal storage. The first time 1.1.0 runs it imports the old settings (needs root, which the app already uses to restart the launcher). Without root, settings go back to defaults.
- Hot reload (applying a module update without restarting the launcher or System UI) is planned for a later beta.

**Fixes**
- **Sliders now reach the launcher right away.** The "settings changed" broadcast required the *receiver* to hold the app's signature permission. System UI passed that check, the launcher did not, and Android dropped the broadcast, so launcher values only applied after restarting it. The broadcast is now sent to each package by name; receivers still only accept it from this app.

**Tested on a Redmi 14C** (HyperOS 3, Android 16, Vector 2.2): both APKs, opening and closing apps with button and gesture, recents, control center glass, settings import. Frame counts are the same with both engines.

**Build:** `local-build/build.sh` now produces both APKs. It compiles against a copy of the libxposed API sources (`local-build/libxposed-stub`, Apache-2.0), which are not packaged. With Gradle, `compileOnly("io.github.libxposed:api:102.0.0")`.

## 1.0.3

**Genie: smoother, and closer to how HyperOS animates on its own**
- **About twice as many frames.** The genie's drawing threads were stuck on the two big CPU cores, which System UI's compositor keeps almost full during an animation. They now use every core, and the drawing thread gets a higher priority.
- **The genie draws on every screen refresh.** Before, it only drew when HyperOS sent a new frame of its spring, and HyperOS skips some of them while an app is starting. In those gaps the genie now predicts where the window is.
- **It starts right away.** The first frame now comes 5-35 ms after the tap (it took 75-550 ms before).
- **No white flash when opening apps in dark mode.** The genie now uses the app's own colour, which HyperOS reports a few frames late. Until then it uses black in dark mode and white in light mode, like the system starting windows. No icon in the middle while it grows either, just like stock HyperOS.
- **Cleaner landing when closing.** The icon takes over earlier, while the window is still about twice the icon's size, as stock HyperOS does. It no longer turns into a dark square.
- **No light frame around the window when it starts closing.** That was HyperOS's own floating icon peeking out from under the genie.
- **Fewer captures while closing.** The periodic refresh is gone: each capture froze the compositor for 25-40 ms just as the window landed.

The curtain and the control center glass threads had the same CPU-core problem, so they benefit too.

**Measured on a Redmi 14C** (Helio G81 Ultra, HyperOS 3, Android 16; classic style, strength 1.0, quality 80, 60 Hz). Numbers come from the module's own animation log and Perfetto traces, over several runs opening and closing Settings in dark mode. A "stutter" is a gap of more than 25 ms between two drawn frames.

| | 1.0.2 | 1.0.3 |
|---|---|---|
| Frames drawn, opening | 20-30 | ~49 |
| Stutters, opening | 11-22 | 0-7 |
| Frames drawn, closing | 13-33 | ~60 |
| Stutters, closing | 11-25 | 2-5 |
| Time to first frame | 75-550 ms | 5-35 ms |
| Drawing cost per frame | 15-60 ms | 4-6 ms |
| Genie thread CPUs | 6-7 (big cores only) | 0-7 |

The stutters that remain are waits behind real-time system threads and the GPU, which is shared with HyperOS's own blur. The module can't avoid those on this phone.

**Build:** `local-build/build.sh` also works with apktool 3, which renamed the bundled aapt2.

## 1.0.2

**Genie**
- **Classic genie is now the default style.** If you never changed the style, you'll get it after updating.
- **Smoother start and landing (classic style).** The shape now grows out of the icon and lands in it gradually, instead of jumping at the very first and last frames.

**Recents**
- **Cards only bend when you move them with your finger** (and during the fling after you let go), not during the recents opening animation.
- The bend fades out instead of disappearing at once.
- Cards that the launcher hides or recycles no longer keep the bend (thanks to the fork by ToolDroidYT, see NOTICE).

**Control center and volume**
- **Fixed: the volume bar kept an old liquid-glass image.** Each window (control center, volume) now uses a capture of what's actually behind it, refreshed every time it appears. Until it's ready, the stock HyperOS blur is shown instead of a stale image.
- **Fixed: the glass disappeared after a while** (confirmed on a Redmi 14C).
  - A single failed capture or draw no longer turns the glass off until the next reboot; it only gives up after several failures in a row.
  - When System UI removes and re-adds the control center window, the glass now keeps tracking it.
  - Discarded views are no longer kept in memory.

## 1.0.1

- **New name: HyperSpring** (formerly HyperTweak). Another HyperOS module already uses that name, so this avoids confusion. The package is still `com.icehome.up`: install over 1.0.0 and your settings are kept.
- **Fixed:** the APK could not be installed on Android 16 (it targeted SDK 30; now 35).

## 1.0.0

First public release. It merges three earlier modules into one app. The package stays `com.icehome.up`, so it installs over Ice Home and keeps its settings.

**Launcher**
- Genie effect when opening and closing apps:
  - A cup shape that adapts to where the icon sits.
  - Three styles: classic, Samsung-like and Ice.
  - Drawn with OpenGL on its own thread.
- Drag to close with lamp physics.
- Bending recents, sinking icons and wallpaper zoom.
- Springy glass folders and a shuffling widget stack.
- Safe mode: after 4 crashes within a minute, the animations stop loading and the app shows a notice.

**System UI**
- Curtain transition when switching screens inside an app.
- Liquid-glass control center with edge refraction and colour dispersion (lens from Kyant's AndroidLiquidGlass).
- Tested with the Mods Center iOS Control Center and the stock one.

**App**
- English and Spanish, following the system language; can be changed in About.
- Every setting has a clear name and an explanation: tap the row to expand it.
- Floating liquid-glass bar:
  - Refracts the whole page, edge lens with slight chromatic aberration.
  - No more half-empty bar during page transitions.
- Animated dot-network background.
- About page:
  - Coral and blue glows behind a translucent logo.
  - Compatibility card (Android, HyperOS, launcher and control center versions, and whether HyperTweak is active in each part).
  - Requirements, credits, language, and a **Copy log** button that adds your device info.
- Restart buttons use root (`am force-stop` / `kill`).
  - Without root, System UI (which HyperOS never freezes) restarts the launcher instead.
  - A soft red notice explains root is needed until it has worked once.
- Feature switches are read once the hooked process has its own context. Before, the settings provider rejected the early query and everything stayed on.

**Removed during development:** home entry animation, ColorOS-style control center opening, icon wave and folder opening from the icon.

---

## 1.0.0 (español)

Primera versión pública. Reúne en una sola app tres módulos anteriores. El paquete sigue siendo `com.icehome.up`, así que se instala encima de Ice Home y conserva sus ajustes. Los cambios son los de arriba.

Lo principal:
- La app está en inglés y español.
- Los interruptores ahora se respetan.
- Los botones de reiniciar usan root, y sin root se reinicia a través de la interfaz del sistema.
- La barra de cristal es nueva, con aberración cromática.
- El fondo de puntos es animado.
- «Acerca de» tiene brillos de color y un logo translúcido.
- Hay un aviso de dispositivo probado: Redmi 14C, HyperOS 3.
