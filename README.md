# Stardust 星尘

**English** | [简体中文](README.zh-CN.md)

Liquid glass, particle effects and anti-recall for WeChat on Android — an Xposed module (LSPosed / Vector, classic `de.robv.android.xposed` API).

- **Liquid glass** on the input bar, the tab bar and every pop-up.
- **Particles**: deleted things turn to dust and blow away; a message you send assembles from dust.
- **Anti-recall**: a message the other side recalls stays where it is, with a recall animation.

> **The anti-recall is built in and is ported from [WeKit](https://github.com/Ujhhgtg/WeKit) (GPL-3.0).** How the recall is intercepted and how a recalled message is marked both come from WeKit's `AntiMessageRecall.kt` — thank you. That is also why this project as a whole is licensed under GPL-3.0. You do not need to install WeKit.

The module requests no permissions, has no network access, and does not read or send your messages. The APK comes with a small app of its own (the "星尘" launcher icon): an opening animation, a first-run guide (try the effects, then let it set the module up for WeChat), a hands-on showcase of the glass and the particles, an install check with conflict detection, a few switches, and the notices. The guide asks for root once, only to enable the module and restart WeChat; you can decline and do those steps by hand (see [Download and install](#download-and-install)). Apart from the anti-recall (which intercepts the "message recalled" notice so that the message is kept), it only changes how things *look and move* inside WeChat's own process.

> Not affiliated with Tencent or WeChat. Use at your own risk — see [Disclaimer](#disclaimer).

## Demo

Recorded on the author's phone (OnePlus 9 Pro, WeChat 8.0.78, dark mode). Unrelated parts of the screen are blacked out.

**Light on the input bar** — the rim highlight follows your finger

<img src="docs/demo-input-light.gif" width="420" alt="Light on the input bar">

**The "+" (more) card** — liquid glass with a jelly feel; the animation can be interrupted halfway

<img src="docs/demo-more-card.gif" width="420" alt="The more card">

**Sending a message** — the bubble assembles from particles

<img src="docs/demo-send.gif" width="420" alt="Particles when sending a message">

**Receiving, the other side recalls, anti-recall** — the recalled message blows away into the notice, then assembles back in place

<img src="docs/demo-recall.gif" width="420" alt="Recall animation and anti-recall">

**The droplet on the tab bar** — the selected tab is a glass slider you can drag

<img src="docs/demo-tabbar.gif" width="420" alt="The droplet slider on the tab bar">

## Download and install

No need to build it yourself: get `stardust-0.1.3.apk` from [Releases](https://github.com/MichaelXZY6/Stardust/releases/latest).

Requirements: a rooted phone with LSPosed or Vector; Android 13 or newer; WeChat 8.0.78 (on other versions parts may not work, see [Status](#status)).

1. Install the APK like any other app. A "星尘" (Stardust) icon appears on the home screen.
2. Open Stardust. The first time, it walks you through a short guide (shown once); just keep tapping "下一步" (Next):
   - Try it first: drag the glass droplets, tap a sample message away. These two steps must be done before you can go on.
   - Check the phone: Android version, WeChat version, whether the glass shader works.
   - Grant root once. Magisk shows a prompt: allow it. KernelSU / APatch show no prompt: open their manager → Superuser, switch "星尘" on, then come back and tap "再试一次" (Try again).
   - One-tap activation: enables Stardust in LSPosed / Vector and adds WeChat to its scope for you.
   - Restart WeChat, then confirm that the module is really running inside it.
3. Open WeChat. If the input bar and the tab bar are glass, it works.

**What root is used for.** Three things only: enabling Stardust in the module manager, adding WeChat (`com.tencent.mm`) to Stardust's scope, and force-stopping WeChat so that it starts again with the module. The first two go through the manager's own command line (`/data/adb/lspd/cli`); if your manager does not have it, the guide switches to the manual steps by itself. Every command it runs is in `src/dev/xiao/stardust/AppGuide.java`, a handful of lines. A cloned (second-user) WeChat has to be ticked in the manager by hand.

**Without root access for the app.** Tap "不给 root，我自己手动来" (No root, I'll do it by hand) in the guide, then:

1. Open the LSPosed / Vector manager → Modules → "星尘" (Stardust) → switch it on.
2. Scope: **WeChat only** (`com.tencent.mm`); it is usually ticked for you.
3. **Force-stop** WeChat in the system settings and open it again.

Not sure later whether it works? Open Stardust → the "检查" (Check) tab. It asks the module inside WeChat whether it is running, shows the WeChat version, lists other modules that may clash, and says what to do about each; "重新引导" there runs the guide again.

Updating: install the new APK over the old one and force-stop WeChat once. Uninstalling: remove "星尘" from the system app list and force-stop WeChat.

If you use another module that already replaces WeChat's bottom tab bar (WeChat-LiquidGlass, for example), turn one of them off: the Check tab can switch Stardust's glass tab bar off. Running next to WeKit is fine: anti-recall is handed over to WeKit automatically.

The Check tab has four switches: built-in anti-recall (auto / always on / off), glass tab bar, particle animations, glass animation speed. Changes are stored inside WeChat and survive a restart. Finer values: see "Tuning without rebuilding" below.


## What it does

**Liquid glass** (real refraction, dispersion, rim highlights and continuous-curvature corners, drawn with AGSL shaders)

- Chat input bar: the voice key, the text field and the plus key are separate pieces of glass that refract the chat behind them; they bulge when pressed, stretch when dragged, and fuse like droplets when they get close.
  - With text, the field grows to the right and swallows the plus key, and a green "Send" pill pops in; when the text no longer fits on one line the three pieces fuse into one rounded panel, text across the full width on top, keys in a row underneath.
  - Tapping "+" or the emoji key no longer pushes a whole panel up from the bottom: the glass itself grows into a card floating above the input bar (300 × 188 for plus, right-aligned; full width × 196 for emoji). The content is still WeChat's own page with all its functions; horizontal swipes inside the card page and scroll as usual.
  - All glass animations run at 0.6× speed by default (`speed`).
- Home top bar: the title, search and "+" each sit on their own piece of glass (the text and icons are still WeChat's, in their original places), and the bar's solid background becomes a top-to-bottom fade that follows WeChat's dark or light colour.
  - Tap "+" and that glass ball grows into the menu card; tap anywhere and it shrinks back into the ball. Same springs as the plus card in chats.
- Pop-ups: the long-press message menu, the "+" menu on other pages, confirmation dialogs and bottom sheets.
- Bottom tab bar: a floating glass pill with a draggable "droplet" on the selected tab.

**Particle dissolve** (the "Thanos snap": the thing breaks into dust and is blown away, then the gap closes)

- Deleting a message, deleting several messages with multi-select, deleting or hiding a chat, clearing a chat history.
- Deleting a contact, blocking, removing a group member, deleting a Moments post, and other destructive actions the module recognises by the label you tapped.

**Anti-recall (built in, ported from [WeKit](https://github.com/Ujhhgtg/WeKit)) and the recall animation**

- A message the other side recalls does not disappear: it stays in place, the bubble is dimmed and a small red badge ("撤") is drawn next to it. Your own recalls work as usual.
- If you are watching when it happens: the row dissolves, a "recalled a message" note appears in its place, and after a moment the kept message **reassembles from particles**.
- If you were not in that chat: the next time you open it the message's place first shows the "recalled a message" note; once the note has been on screen in front of you for two seconds it blows away and the message reassembles. If the message is not on screen nothing plays: the two seconds only start when you scroll to it. Each recall is played once; several of them start 0.3 s apart.
- While the note is shown the row folds down to the note's height (no large blank where a recalled picture was) and opens again when the note blows away.
- Until you have seen a kept recall, that chat's preview on the main page shows the recall note first; it goes back to the kept message after you open the chat and watch it (only the text on screen is changed, never WeChat's data).
- Running next to WeKit is fine, and automatic by default: when the module sees WeKit running inside WeChat it does not intercept recalls itself and leaves anti-recall entirely to WeKit, only playing the animation (make sure WeKit's own anti-recall is switched on, otherwise neither of them keeps the message). Without WeKit it intercepts recalls itself. To intercept regardless of WeKit, set `antirecall` to 1 (with both on, each recall is handled by whichever sees it first); 0 = never intercept.
- With `antirecall` at 0 and no other anti-recall module: the bubble dissolves and the message is gone, as WeChat intended.

**Send animation**

- A message you have just sent **assembles from particles** into its bubble. It works for every kind of message (text, image, voice, video, sticker, file …), because the module does not care how you sent it — it only watches for a new row of your own in the chat list.
- Messages sent from another screen (photo picker, contact card, location, transfer, red packet) start assembling after you are back in the chat and the page transition has finished.
- New incoming messages assemble from particles the same way (`send.in` 0 limits it to your own messages).

## Status

This is a personal project that was developed and used on exactly one setup:

| | |
|---|---|
| Phone | OnePlus 9 Pro, Android 16 |
| WeChat | 8.0.78 |
| Framework | Vector (LSPosed fork) on KernelSU |
| Minimum Android | 13 (API 33) — AGSL `RuntimeShader` is required |

WeChat's obfuscated class names change between versions. Most of the module finds things by structure (view types, field names, the text on the button you tapped), but a few places use names checked on 8.0.78 only. On other versions parts may silently do nothing. Nothing in the module is meant to crash WeChat when something is not found — it logs a line and stays out of the way.

What has and has not been confirmed on a device:

- In daily use on the setup above: glass input bar, pop-ups, tab bar; dissolve when deleting a single message; the recall animation (with the message kept by WeKit at the time).
- Send animation: seen on the device for text, emoji, voice messages, photos (picked from the album), contact cards, location and forwarded files; photos and contact cards were also checked frame by frame in a screen recording. Transfers and red packets were not tried (they take the same path).
- **The built-in anti-recall** ran on the author's phone for one evening: a dozen recalls by other people were all kept, and the "note first, reassemble two seconds later" replay ran in order when the chat was opened (according to the log). How the badge and the dimming look was not reviewed message by message; whether the marks survive a WeChat restart, and group chats, were not checked specifically. WeKit's anti-recall was switched on that evening too, and every recall happened to be taken by this module first. The author's own phone has since gone back to WeKit's anti-recall (`antirecall` = 0), so this part is not in daily use there.
- **The input-bar cards** ("+" and emoji growing into glass cards) were used on the author's phone in the latest build: the bar no longer jumps with WeChat's panel while a card opens or closes. WeChat moves its panel during the draw step, so the module measures again in that same step and corrects within the frame; each open/close logs how many frames were corrected and how many were missed (0 missed on the author's phone). Not reviewed frame by frame from a recording.
- Widening the text field to the full panel in multi-line mode, and moving WeChat's "full-screen input" key into the bottom row, are recent changes the author **has not specifically verified yet**.
- Implemented but **not yet confirmed on a device**: multi-select delete, deleting a chat from the main list (after its latest fix) and the rarer delete actions.
- **Handing over to WeKit when it is present** is new: the way WeKit is recognised was checked on the author's phone (it is recognised while WeKit is active), but the whole path after the hand-over has not been verified specifically.
- **The bundled app** (opening, showcase, check, notices) opens on the author's phone, and the glass and the particles render; asking WeChat for the status and storing the switches inside WeChat have not been verified with this APK enabled for WeChat.
- **The first-run guide**: the opening, the two try-it steps, the phone check and the root request (its "no root" message) were seen on the author's phone; one-tap activation after root is granted has been run once on the author's phone (KernelSU + Vector: afterwards the module was enabled with WeChat in its scope); whether the last two steps — restarting WeChat and confirming — behaved exactly as the screen says was not checked separately.
- **The home top bar glass and the "+" menu card** are the newest addition, used for one evening on the author's phone in dark mode, through several rounds of fixes. Confirmed: the bar attaches (after a cold start it keeps looking for ten seconds), "+" grows from the ball into the card and back, and the duplicate title row WeChat keeps inside the list is hidden (from logs and the author's own eyes). **Not looked at**: light mode; the Contacts, Discover and Me tabs; other WeChat versions.
- The APK built from this standalone repository has been enabled for WeChat once on the author's phone (the build without the home top bar); the build with the home top bar has been used in a private build (same sources plus unrelated extras), and this APK itself has not been enabled for WeChat yet.

## Building it yourself (optional)

No Gradle and no network: one shell script that calls `javac`, `d8`, `aapt2`, `zipalign` and `apksigner`.

Requirements: JDK 17+, an Android SDK with any `build-tools` and a `platforms/android-33` or newer.

```bash
bash build.sh         # -> out/stardust-0.1.3.apk
bash build.sh check      # compile only
bash build.sh install    # build, install over adb, restart WeChat
```

Environment variables: `ANDROID_SDK_ROOT` (or `ANDROID_HOME`), `JAVA_HOME`, `STARDUST_BUILD_TOOLS`, `STARDUST_PLATFORM`, `STARDUST_KEYSTORE`, `STARDUST_KEYSTORE_PASS`, `STARDUST_KEY_ALIAS`. Without a keystore the script signs with the standard Android debug key (`~/.android/debug.keystore`, created if it does not exist; it is outside the repository).

The Xposed API is not downloaded: `stubs/` contains signature-only stand-ins that are used at compile time and left out of the APK.

## Tuning without rebuilding

Every number worth tuning can be changed at runtime with a broadcast. Values set this way live in memory only and reset when WeChat restarts (only the four switches in the Stardust app are stored).

```bash
adb shell am broadcast -a dev.xiao.stardust.SET -p com.tencent.mm --es k <key> --ef v <value>
```

| Key | Default | Meaning |
|---|---|---|
| `dust` | 1 | All particle effects on/off |
| `send` | 1 | Send animation on/off |
| `send.in` | 1 | Incoming messages assemble too (0 = only your own) |
| `send.back` | 0.5 | Seconds to wait after returning from another screen before assembling (lets the page transition finish) |
| `send.live` | 80 | While the particles fly, re-capture the row every this many ms and swap in the latest picture (0 = use the first capture only) |
| `send.dump` | 0 | Developer aid: 1 = save every captured row as a PNG in WeChat's cache directory (the pictures show your messages; delete them afterwards) |
| `in.speed` | 1.3 | Speed of "assemble from particles", shared by sending and by the return after a recall (higher = faster) |
| `in.spread` | 3.2 | How far out the particles come in from (1 = same distance as a dissolve) |
| `antirecall` | -1 | Built-in anti-recall: -1 = automatic (left to WeKit when it is running), 1 = always on, 0 = recalls are not intercepted |
| `send.deep` | 0 | 1 = capture the row through an off-screen hardware canvas instead of a software redraw |
| `recall` | 1 | Recall animation on/off |
| `recall.replay` | 1 | Replay recalls you did not see |
| `recall.hold` | 3.0 | Seconds the "recalled" note stays when you watched the recall happen |
| `recall.replayHold` | 2.0 | For a missed recall: seconds the note is shown before the animation starts |
| `recall.stagger` | 300 | When several missed recalls are waiting, start one every this many ms (they overlap) |
| `recall.fold` | 1 | While the note is shown, fold the row down to the note's height (0 = keep the recalled message's full height as blank space) |
| `recall.foldPad` / `recall.foldMs` | 10 / 240 | Padding above and below the note when folded (dp) / milliseconds for folding and unfolding |
| `recall.preview` | 1 | While a kept recall has not been seen yet, the chat's preview on the main page shows the recall note first |
| `dust.cell` | 0.5 | Particle size (dp) |
| `dust.sweep` / `dust.life` | 0.52 / 1.0 | Seconds for the sweep across / lifetime of one particle |
| `dust.gapMs` | 380 | How long the gap takes to close after a dissolve |
| `dust.tail` | 700 | How long to keep watching for more rows after the first one disappears (multi-select) |
| `tabbar` | 1 | Glass bottom tab bar (read once at start) |
| `frost` | 1 | The slight blur behind the glass (0 = perfectly clear) |
| `vol.on` / `vol.tilt` | 1 / 1 | Extra depth shading / highlights that follow device tilt |
| `speed` | 0.6 | Speed of every glass animation (1 = original, smaller = slower) |
| `card` | 1 | "+" and emoji grow into glass cards (0 = WeChat's own bottom panel) |
| `card.w` / `card.h` / `card.emojiH` | 300 / 188 / 196 | Plus card width and height, emoji card height (scaled from a 360dp-wide screen) |
| `card.fit` | 1 | Resize WeChat's emoji page to the card's height so its bottom row of keys is not cut off (0 = leave it, show only its top part) |
| `card.eager` | 1 | The glass starts growing on tap, without waiting for WeChat to show the page |
| `bar.smooth` | 1 | Continuous-curvature corners on the input-bar glass (0 = plain arcs) |
| `bar.late` | 1 | Correct the bar's position during the draw step while a card opens or closes (0 = off; the bar lags one frame) |
| `top.glass` | 1 | Glass and fade on the home top bar (0 = leave the bar as WeChat draws it) |
| `top.ball` / `top.pill` / `top.fade` | 34 / 34 / 18 | Diameter of the search and "+" balls, height of the title pill, how far the fade reaches below the bar (dp) |
| `plus.anim` | 1 | The home "+" menu grows out of the glass ball (0 = treat it like any other pop-up) |
| `trace` | 0 | Log which table WeChat deletes from (names and numbers masked) |
| `probe.note` | 0 | Developer aid: record pop-up windows to a file in WeChat's cache |

There are many more (`bar.*`, `card.*`, `panel.*`, `pop.*`, `tab.*`, `vol.*`); search the sources for `Tune.f(`.

Two keys are commands rather than values: `dust.test` plays a dissolve-and-return on the row in the middle of the screen, `send.test` replays the send animation on the newest message in view. Neither deletes or sends anything.

There is also `recall.test`, which plays the recall animation without anyone recalling anything (nothing is recalled, deleted or sent). Value 1 = the lowest message in view, as a missed recall (note first, then the message reassembles); 2 = as a live recall (dissolve, note, reassemble); 3 and 4 = the same on the tallest row in view; 5 = on the main page, the first chat's preview shows the recall note for five seconds and then goes back.

Logs: `adb logcat -s Stardust`.

## How it works

- **Glass.** `engine/` is a Java port of Kyant's liquid-glass library: a rounded-rectangle SDF, refraction with dispersion, highlights and shadows, all in AGSL. The module wraps WeChat's own views as the "backdrop" (`ViewSource`, `GlassShot`) and paints glass panels behind WeChat's untouched buttons and text fields (`ChatBar`, `Popups`, `Pieces`, `TabGlass`, `Looks`, `Volume`).
- **Dissolve.** `Dust` snapshots a view, cuts it into cells and animates one GL point per cell in a vertex shader on a transparent `TextureView` above the window. Each particle's position is a closed-form function of time, so running time backwards reassembles the picture exactly.
- **When to dissolve.** `Vanish` does not hook any delete function. It notices that you tapped something labelled like a destructive action, snapshots the lists on screen, and when a row is really gone it plays the dust at that row's old place and holds the gap open until the particles have left.
- **Home top bar.** `TopBar` puts one fused glass view at the very bottom of the bar (its backdrop is the live content area, not a screenshot) and swaps WeChat's solid background for a gradient of the same colour; `TopPlus` keeps a hidden glass card in the page's window that takes over from the bar's ball when the "+" menu pops up and grows to the menu's size, while the rows inside remain WeChat's. Neither blocks or delays WeChat's own open and close.
- **Anti-recall.** `AntiRecall` (ported from WeKit) runs after WeChat has parsed a "message recalled" notice and blanks the type in the parsed result, so WeChat does not treat it as a recall and the original message stays untouched. This is the only place where the module changes WeChat's data. The ids of kept messages are recorded in a text file in WeChat's private directory so that they can be marked.
- **Recall animation.** `Recall` listens to the same parser, finds the row, checks whether the message was kept (by this module or another one), and plays either the dissolve alone or dissolve → note → reassemble.
- **Send.** `Send` watches the chat list before each frame. A row that shows up for the first time and was created seconds ago (your own, or an incoming one) is hidden before it is ever drawn, captured, assembled from particles and then revealed. A new row is usually not complete yet when it appears (text not drawn, image still loading, no duration on a voice message), so while the particles fly the row is re-captured every few frames and the particle texture is replaced with the latest picture; the "sending" spinner is left out of the capture.

Source map:

| Path | What is in it |
|---|---|
| `src/dev/xiao/stardust/` | The module: `Main` (entry), `ChatBar`, `Popups`, `TabGlass`, `Vanish`, `AntiRecall`, `Recall`, `Send`, `Dust`, `Rows`, `Tune`, developer aids (`Probe`, `Trace`, `Peek`, `DustCheck`, `ShaderCheck`) |
| `src/dev/xiao/stardust/tabbar/` | The floating tab bar, taken from liuran001/WeChat-LiquidGlass (MIT) |
| `engine/dev/xiao/stardust/` | The liquid-glass engine (Java port, see notices) |
| `stubs/` | Compile-time stand-ins for the Xposed API |

Code comments are in Chinese. Some comments in `engine/` mention design notes and desktop tests that are not part of this repository.

## Known limits

- Glass behind pop-ups uses a snapshot of the page taken when the pop-up opens, not a live backdrop.
- The plus card is shorter than WeChat's page: icons and labels are all there, but the row of page dots at the very bottom is cut off (swiping between pages still works).
- The card glass grows at 0.6× speed while WeChat's own panel still moves underneath at its original speed; the two are not on the same clock.
- Home top bar: the status-bar strip stays solid; the fade starts below it. The search and "+" balls are only 34dp wide — the two icons' centres are 40dp apart, so anything larger would merge them.
- The home "+" menu stays where WeChat puts it (below the bar), so the top-right corner is empty while the menu is open.
- When you pull the home list down to the mini-program panel, WeChat's own second copy of "title, search, +" on the panel's bottom edge is hidden (otherwise it shows through under the top bar in normal use); only the grey edge remains, and tapping it still returns to the home page.
- The top bar is recognised by its structure in 8.0.78. On a version where it is not found, the bar is left as WeChat draws it.
- Dialogs that WeChat draws entirely by itself get a glass panel but their buttons cannot be reshaped.
- Rows whose content is drawn outside the normal view pipeline may come out incomplete in a software snapshot (`send.deep` exists for that case).
- The particles are drawn on a `TextureView` above the window, and every frame needs WeChat's own main thread to reach the screen. Right after sending a photo or a file WeChat is busy, so the particles drop frames (visible, but not as smooth as for a text message).
- After a page has been covered by another page its particle canvas is no longer reliable; the module rebuilds it the next time it is needed, which takes a frame or two.
- The anti-recall and the recall animation need WeChat's notice parser. Its name is read from WeKit's cache if WeKit is installed, otherwise the name checked on 8.0.78 is used. On another WeChat version without WeKit, both may silently do nothing (messages are recalled as usual).
- Only the basic behaviour of WeKit's anti-recall was ported: your own recalls are not kept, and a kept message is marked inside the chat only, not in the chat-list preview.

## Credits and licences

Stardust is licensed under the [GNU General Public License, version 3 (GPL-3.0)](LICENSE).

**The anti-recall comes from WeKit.** [`AntiRecall.java`](src/dev/xiao/stardust/AntiRecall.java) is a Java port of `AntiMessageRecall.kt` from [Ujhhgtg/WeKit](https://github.com/Ujhhgtg/WeKit) (GPL-3.0): the way the recall is intercepted, how much the bubble is dimmed, and the badge's colours and placement rule are WeKit's. What was changed is listed at the top of that file and in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). WeKit is GPL-3.0, so this project as a whole is GPL-3.0 too. If you want a full set of WeChat enhancements, use WeKit itself.

It also contains code derived from the projects below (their licences are all compatible with GPL-3.0) — what was taken and what was changed is listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), licence texts are in [`licenses/`](licenses/):

- [Ujhhgtg/WeKit](https://github.com/Ujhhgtg/WeKit) — GPL-3.0 (anti-recall)
- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) and [Kyant0/Shapes](https://github.com/Kyant0/Shapes) — Apache-2.0
- [Abdullajon1881/LiquidGlass](https://github.com/Abdullajon1881/LiquidGlass) — Apache-2.0
- [QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView) — MIT
- [iyinchao/liquid-glass-studio](https://github.com/iyinchao/liquid-glass-studio) — MIT
- [liuran001/WeChat-LiquidGlass](https://github.com/liuran001/WeChat-LiquidGlass) — MIT

Referenced for the look only, no code used: Telegram's `ThanosEffect` (the dissolve).

## Disclaimer

This project is for learning and personal use. It modifies the appearance of a third-party app at runtime; that may violate the app's terms of service, and any consequence of using it (including account restrictions) is yours alone. "WeChat" is a trademark of Tencent. The software is provided "as is", without warranty of any kind.
