# 星尘 Stardust

**简体中文** | [English](README.en.md)

给安卓微信加上**液态玻璃**、**粒子动画**和**防撤回**的 Xposed 模块（LSPosed / Vector）。

- **液态玻璃**：聊天输入栏、主页顶栏、底栏、各种弹出菜单和对话框。
- **粒子**：删东西时碎成星尘吹走；发消息、收消息时从星尘拼成气泡。
- **防撤回**：对方撤回的消息留在原地，还有一段撤回动画。

不申请任何权限，不联网，不读取、不发送你的消息。

> 防撤回移植自 [WeKit](https://github.com/Ujhhgtg/WeKit)（GPL-3.0），在此致谢；本项目因此整体以 GPL-3.0 开源。不需要另外安装 WeKit。
>
> 与腾讯、微信没有任何关系，使用后果自负，见文末[免责声明](#免责声明)。

## 效果展示

| 输入栏的光效 | “+”卡片 |
|:---:|:---:|
| <img src="docs/demo-input-light.gif" width="300" alt="输入栏的光效"> | <img src="docs/demo-more-card.gif" width="300" alt="更多功能卡片"> |
| **发消息：从粒子拼出来** | **撤回动画和防撤回** |
| <img src="docs/demo-send.gif" width="300" alt="发送消息的粒子动画"> | <img src="docs/demo-recall.gif" width="300" alt="撤回动画和防撤回"> |
| **底栏的水滴** | |
| <img src="docs/demo-tabbar.gif" width="300" alt="底栏的水滴滑块"> | |

## 下载安装

到 [Releases](https://github.com/MichaelXZY6/Stardust/releases/latest) 下载 `stardust-0.1.3.apk`。

**要求**：手机已 root，装好 LSPosed 或 Vector；安卓 13 及以上；微信 8.0.78（别的版本个别功能可能不生效）。

1. 装上安装包，打开桌面上的“星尘”。
2. 跟着引导点“下一步”。它会请你给一次 root 授权，替你启用模块、把微信勾进作用域、重启微信。
3. 打开微信，输入栏和底栏变成玻璃就是装好了。

常见情况：

- **不想给 root**：引导里选“自己手动来”，到 LSPosed / Vector 里启用“星尘”，作用域只勾微信，再把微信强行停止后重新打开。
- **更新**：下载新版覆盖安装，强行停止一次微信。
- **不确定装没装好**：打开“星尘”→“检查”页，它会告诉你模块在不在、有没有冲突的模块。防撤回、底栏玻璃、粒子、动画速度四个开关也在这里。
- **已经装了 WeKit**：可以一起用，防撤回自动交给 WeKit。装了别的会替换底栏的模块，两边关掉一个。
- **出了问题**：到 [Issues](https://github.com/MichaelXZY6/Stardust/issues) 反馈。加了作者微信的（二维码见下面“赞赏”一节），在和作者的聊天里点“+”翻到最后一页，点“上传完整日志”就能把日志发给作者。

## 赞赏

觉得好用，就投喂一个小面包吧。这是督促作者更新、修 bug 最管用的办法。

投喂之后，可以让作者给你**定制专属微信**（真的什么都可以！）。

也可以直接加作者微信，作者心情好的话会考虑免费定制哦。

| 赞赏码 | 加作者微信 |
|:---:|:---:|
| <img src="docs/sponsor.jpg" width="240" alt="微信赞赏码"> | <img src="docs/contact.jpg" width="240" alt="作者的微信二维码"> |

## 更多

- [详细说明](docs/details.zh-CN.md)：每项功能的细节、哪些验证过哪些没有、可调的参数、原理、已知的限制。
- 自己打包：`bash build.sh`（要 JDK 17 以上和安卓 SDK，不用 Gradle、不用联网），细节也在详细说明里。

## 致谢与许可

以 [GPL-3.0](LICENSE) 开源。

防撤回（[`AntiRecall.java`](src/dev/xiao/stardust/AntiRecall.java)）是 [Ujhhgtg/WeKit](https://github.com/Ujhhgtg/WeKit)（GPL-3.0）里 `AntiMessageRecall.kt` 的 Java 移植。想要完整的微信增强功能，请直接用 WeKit。

另外用到了这些项目的代码，取了什么、改了什么写在 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，许可全文在 [`licenses/`](licenses/)：

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)、[Kyant0/Shapes](https://github.com/Kyant0/Shapes)、[Abdullajon1881/LiquidGlass](https://github.com/Abdullajon1881/LiquidGlass)（Apache-2.0）
- [QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView)、[iyinchao/liquid-glass-studio](https://github.com/iyinchao/liquid-glass-studio)、[liuran001/WeChat-LiquidGlass](https://github.com/liuran001/WeChat-LiquidGlass)（MIT）

只参考了样子、没有用代码：Telegram 的 `ThanosEffect`。

## 免责声明

本项目仅供学习和个人使用。它在运行时修改第三方应用的外观，这可能违反该应用的服务条款；使用它带来的任何后果（包括账号受限）由使用者自己承担。“微信”是腾讯公司的商标。软件按“原样”提供，不附带任何担保。
