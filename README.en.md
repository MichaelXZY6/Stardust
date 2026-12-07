# Stardust 星尘

[简体中文](README.md) | **English**

Liquid glass, particle effects and anti-recall for WeChat on Android: an Xposed module (LSPosed / Vector).

- **Liquid glass** on the chat input bar, the home top bar, the tab bar, and pop-up menus and dialogs.
- **Particles**: deleted things turn to dust and blow away; messages you send or receive assemble from dust.
- **Anti-recall**: a message the other side recalls stays where it is, with a recall animation.

It requests no permissions, has no network access, and does not read or send your messages.

> The anti-recall is ported from [WeKit](https://github.com/Ujhhgtg/WeKit) (GPL-3.0), with thanks; that is why this project as a whole is GPL-3.0. You do not need to install WeKit.
>
> Not affiliated with Tencent or WeChat. Use at your own risk; see the [Disclaimer](#disclaimer).

## Demo

| Light on the input bar | The "+" card |
|:---:|:---:|
| <img src="docs/demo-input-light.gif" width="300" alt="Light on the input bar"> | <img src="docs/demo-more-card.gif" width="300" alt="The more-functions card"> |
| **Sending: assembled from particles** | **Recall animation and anti-recall** |
| <img src="docs/demo-send.gif" width="300" alt="Particle animation when sending"> | <img src="docs/demo-recall.gif" width="300" alt="Recall animation and anti-recall"> |
| **The tab bar droplet** | |
| <img src="docs/demo-tabbar.gif" width="300" alt="The tab bar droplet"> | |

## Download and install

Get `stardust-0.1.3.apk` from [Releases](https://github.com/MichaelXZY6/Stardust/releases/latest).

**Requirements**: a rooted phone with LSPosed or Vector; Android 13 or newer; WeChat 8.0.78 (on other versions parts may not work).

1. Install the APK and open "星尘" (Stardust) from the home screen.
2. Follow the guide and keep tapping "下一步" (Next). It asks for root once, then enables the module, adds WeChat to its scope and restarts WeChat for you.
3. Open WeChat. If the input bar and the tab bar are glass, it works.

Common cases:

- **No root for the app**: choose the manual option in the guide, enable "星尘" in LSPosed / Vector with WeChat as the only scope, then force-stop WeChat and open it again.
- **Updating**: install the new APK over the old one and force-stop WeChat once.
- **Not sure it works**: open Stardust → the "检查" (Check) tab. It tells you whether the module is running and whether another module clashes. The four switches (anti-recall, glass tab bar, particles, animation speed) are there too.
- **Already using WeKit**: both can run together; anti-recall is handed over to WeKit. If another module replaces the tab bar, turn one of the two off.
- **Something is wrong**: open an [issue](https://github.com/MichaelXZY6/Stardust/issues). If you have the author on WeChat (QR code under Support below), open that chat, tap "+", go to the last page and tap "上传完整日志" (upload full log) to send the log.

## Support

If you like it, feed the author a small piece of bread. Nothing gets updates and bug fixes moving faster.

In return you can ask the author for a **WeChat customised just for you** (really, anything!).

You can also just add the author on WeChat; in a good mood, the author may do a customisation for free.

| Tip code | Add the author on WeChat |
|:---:|:---:|
| <img src="docs/sponsor.jpg" width="240" alt="WeChat tip code"> | <img src="docs/contact.jpg" width="240" alt="The author's WeChat QR code"> |

## More

- [Details](docs/details.md): each feature in depth, what has and has not been verified, tunables, how it works, known limits.
- Building it yourself: `bash build.sh` (JDK 17+ and an Android SDK; no Gradle, no network). See the details page.

## Credits and licences

Licensed under [GPL-3.0](LICENSE).

The anti-recall ([`AntiRecall.java`](src/dev/xiao/stardust/AntiRecall.java)) is a Java port of `AntiMessageRecall.kt` from [Ujhhgtg/WeKit](https://github.com/Ujhhgtg/WeKit) (GPL-3.0). If you want a full set of WeChat enhancements, use WeKit itself.

It also contains code derived from the projects below; what was taken and what was changed is listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), licence texts are in [`licenses/`](licenses/):

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass), [Kyant0/Shapes](https://github.com/Kyant0/Shapes), [Abdullajon1881/LiquidGlass](https://github.com/Abdullajon1881/LiquidGlass) (Apache-2.0)
- [QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView), [iyinchao/liquid-glass-studio](https://github.com/iyinchao/liquid-glass-studio), [liuran001/WeChat-LiquidGlass](https://github.com/liuran001/WeChat-LiquidGlass) (MIT)

Referenced for the look only, no code used: Telegram's `ThanosEffect`.

## Disclaimer

This project is for learning and personal use. It modifies the appearance of a third-party app at runtime; that may violate the app's terms of service, and any consequence of using it (including account restrictions) is yours alone. "WeChat" is a trademark of Tencent. The software is provided "as is", without warranty of any kind.
