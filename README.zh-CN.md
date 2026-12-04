# 星尘 Stardust

[English](README.md) | **简体中文**

给安卓微信加上液态玻璃、粒子动画和防撤回的 Xposed 模块（LSPosed / Vector，老式 `de.robv.android.xposed` 接口）。

- **液态玻璃**：输入栏、底栏、各种弹出界面。
- **粒子**：删东西时碎成星尘吹走；发消息时从星尘拼成气泡。
- **防撤回**：对方撤回的消息留在原地，并且有一段撤回动画。

> **防撤回是内置的，移植自 [WeKit](https://github.com/Ujhhgtg/WeKit)（GPL-3.0）。** 拦撤回的办法、被撤回消息的标记方式都来自 WeKit 的 `AntiMessageRecall.kt`，在此致谢；也正因为如此，本项目整体以 GPL-3.0 开源。不需要另外安装 WeKit。

模块自己没有界面、不联网，不读取、不发送你的任何消息。除了防撤回（拦下“撤回通知”，让被撤回的消息留着），其余功能只改微信里的东西**长什么样、怎么动**。

> 与腾讯、微信没有任何关系。使用后果自负，见文末[免责声明](#免责声明)。

## 能做什么

**液态玻璃**（真的折射、色散、亮边和连续曲率圆角，用 AGSL 着色器画的）

- 聊天输入栏：输入框和几个圆按钮坐在玻璃上，玻璃折射的是后面的聊天内容。
- 各种弹出界面：长按消息的菜单、右上角“+”菜单、确认对话框、底部弹出的面板。
- 底栏：一条悬浮的玻璃胶囊，选中的那一格上有一颗可以拖着走的“水滴”。

**粒子消散**（灭霸响指那种：东西碎成一粒一粒被风吹走，然后空位再合上）

- 删一条消息、多选删一批消息、删除聊天或“不显示该聊天”、清空聊天记录。
- 删好友、拉黑、移出群成员、删朋友圈等——模块按你点的那个按钮上的字来认“这是在清除东西”。

**防撤回（内置，移植自 [WeKit](https://github.com/Ujhhgtg/WeKit)）和撤回动画**

- 对方撤回的消息不会消失：留在原地，气泡变淡，旁边多一个小红标“撤”。你自己撤回的照常撤回。
- 撤回发生时你正看着：那一行碎成粒子吹走，原位出现一行“对方撤回了一条消息”，停一会儿，被留住的消息再**从粒子拼回来**。
- 撤回发生时你不在那个聊天里：下次点进来，先看到“对方撤回了一条消息”这行字，过两秒，字吹走，消息从粒子拼回来。每条只演一次；一次有好几条就每隔 0.3 秒开演一条。
- 和 WeKit 同时装着也可以：每一条撤回只会由其中一家处理（谁先看到归谁），动画两种情况都有。想全交给 WeKit，把 `antirecall` 设成 0。
- 把 `antirecall` 设成 0 而且没有别的防撤回模块时：对方撤回，气泡碎成粒子吹走，消息照常消失。

**发消息动画**

- 你刚发出去的那条消息，**从散开的粒子拼成气泡**。文字、图片、语音、视频、表情、文件……什么格式都一样，因为模块不管你是怎么发的，只盯着聊天列表里“新冒出来的、你自己发的那一行”。
- 要先跳去别的页面再发的（相册选图、名片、位置、转账、红包）：回到聊天、页面滑回来之后才开始拼，不会被转场盖住。

## 现状

这是个人项目，只在下面这一套环境上开发和使用过：

| | |
|---|---|
| 手机 | 一加 9 Pro，安卓 16 |
| 微信 | 8.0.78 |
| 框架 | Vector（LSPosed 分支），KernelSU |
| 最低安卓版本 | 13（API 33）——要用 AGSL `RuntimeShader` |

微信每个版本的混淆类名都会变。模块大部分地方是按“结构”认东西的（视图类型、字段名、你点的按钮上的字），但有几处用的是只在 8.0.78 上核对过的名字。换了版本，个别功能可能悄悄不生效。找不到东西时模块只记一行日志、自己让开，不会故意让微信崩。

哪些在真机上确认过、哪些没有：

- 在上面那套环境上天天在用：玻璃输入栏、弹出界面、底栏；删单条消息的消散；撤回动画（当时消息是由 WeKit 留住的）。
- 发消息动画：文字、表情、语音在真机上确认过。要先跳去别的页面、发完再回聊天的那几类（照片、名片、位置、转账、红包）前后修了四次，最后一次**还没确认**。
- **内置的防撤回是刚移植进来的**：能编译、能装上、启动正常，但“对方真的撤回一条”这一步**还没在真机上确认**，和 WeKit 同时装着时的分工也还没测过。
- 写好了但**还没在真机上确认**：多选删除、主页删聊天（最近一次修改之后）和不常用的几种删除、没看到的撤回“先出提示字、两秒后再演”。
- 这个独立仓库能打包，但打出来的这一个安装包还没装到手机上试过（作者手机上跑的是同一份源码加上别的无关功能的私人版本）。

## 打包

不用 Gradle、不用联网：一个脚本，直接调 `javac`、`d8`、`aapt2`、`zipalign`、`apksigner`。

需要：JDK 17 以上；安卓 SDK，里面有任意一版 `build-tools` 和 `platforms/android-33` 或更新的。

```bash
./build.sh            # 打包 -> out/stardust-0.1.0.apk
./build.sh check      # 只查编译
./build.sh install    # 打包、用 adb 装到手机、重启微信
```

可用的环境变量：`ANDROID_SDK_ROOT`（或 `ANDROID_HOME`）、`JAVA_HOME`、`STARDUST_BUILD_TOOLS`、`STARDUST_PLATFORM`、`STARDUST_KEYSTORE`、`STARDUST_KEYSTORE_PASS`、`STARDUST_KEY_ALIAS`。没有指定签名文件时，脚本用安卓标准的调试签名（`~/.android/debug.keystore`，没有就现建一个；它不在仓库里）。

Xposed 的接口不用下载：`stubs/` 里是只有方法签名的替身，编译时用一下，不打进安装包。

## 安装

1. 装上安装包，在 LSPosed / Vector 里启用模块。
2. 作用域**只勾微信**（`com.tencent.mm`），模块声明的推荐作用域也只有它。
3. 强行停止微信再打开。

如果你还装了别的会替换微信底栏的模块，两边关掉一个（这边是把 `tabbar` 设成 0，见下）。

## 不重新打包就能调

值得调的数都能在运行时用一条广播改。改的值只在内存里，微信重启就恢复默认。

```bash
adb shell am broadcast -a dev.xiao.stardust.SET -p com.tencent.mm --es k <名字> --ef v <数值>
```

| 名字 | 默认 | 含义 |
|---|---|---|
| `dust` | 1 | 所有粒子效果的总开关 |
| `send` | 1 | 发消息动画开关 |
| `send.in` | 0 | 设成 1：别人发来的消息也拼出来 |
| `send.back` | 0.5 | 从别的页面回到聊天后，等几秒再开始拼（等转场走完） |
| `in.speed` | 1.3 | “从粒子拼出来”的快慢，发消息和撤回后拼回来共用（越大越快） |
| `in.spread` | 3.2 | 粒子从多大一圈飞进来（1 = 和消散时飞出去的距离一样） |
| `antirecall` | 1 | 内置防撤回开关（0 = 不拦撤回） |
| `send.deep` | 0 | 设成 1：改用“离屏硬件画布”拍这一行，而不是普通重画 |
| `recall` | 1 | 撤回动画开关 |
| `recall.replay` | 1 | 没看到的撤回要不要补演 |
| `recall.hold` | 3.0 | 当面撤回时，“对方撤回了一条消息”那行字停几秒 |
| `recall.replayHold` | 2.0 | 补演时，先让你看几秒那行字再开始演 |
| `recall.stagger` | 300 | 等着补演的撤回不止一条时，每隔多少毫秒开演下一条（同时演，互相错开） |
| `dust.cell` | 0.5 | 一粒多大（dp） |
| `dust.sweep` / `dust.life` | 0.52 / 1.0 | 从左扫到右要几秒 / 一粒从出发到消失几秒 |
| `dust.gapMs` | 380 | 消散之后空位合上用多少毫秒 |
| `dust.tail` | 700 | 第一行消失后还继续盯多久（多选删除是一条一条删的） |
| `tabbar` | 1 | 玻璃底栏（只在启动时读一次） |
| `frost` | 1 | 玻璃后面那一点点模糊（0 = 完全透亮） |
| `vol.on` / `vol.tilt` | 1 / 1 | 加强立体感的明暗 / 高光跟着手机倾斜走 |
| `trace` | 0 | 记录微信从哪张表删东西（名字和数字打码） |
| `probe.note` | 0 | 开发用：把弹出的窗口记到微信缓存目录的一个文件里 |

还有很多（`bar.*`、`panel.*`、`pop.*`、`tab.*`、`vol.*`），在源码里搜 `Tune.f(` 就能看到全部。

有两个名字是指令不是数值：`dust.test` 拿屏幕中间那一行演一遍“消散再拼回来”，`send.test` 拿眼前最新一条消息重演一遍发消息动画。两个都不会真的删除或发送任何东西。

看日志：`adb logcat -s Stardust`。

## 原理

- **玻璃。** `engine/` 是 Kyant 液态玻璃库的 Java 移植：圆角矩形距离场、带色散的折射、高光和阴影，全是 AGSL。模块把微信自己的视图包成“玻璃后面的画面”（`ViewSource`、`GlassShot`），在微信原封不动的按钮和输入框背后铺玻璃（`ChatBar`、`Popups`、`Pieces`、`TabGlass`、`Looks`、`Volume`）。
- **消散。** `Dust` 把一个视图拍成图、切成小格，一格一粒，在盖在窗口最上面的一张透明 `TextureView` 上用顶点着色器驱动。每一粒的位置是时间的直接函数，所以把时间倒着走，就是原路飞回来拼成原图。
- **什么时候消散。** `Vanish` 不挂任何“删除”函数。它只是注意到你点了一个看起来是“清除”的按钮，把屏幕上的列表记下来；等某一行真的没了，就在那一行原来的位置放粒子，并且把空位撑到粒子飞走再合上。
- **防撤回。** `AntiRecall`（移植自 WeKit）在微信解析完“撤回通知”之后，把解析结果里的类型抹成空，微信就不把它当撤回处理，原消息一个字不动地留着。这是整个模块唯一改动微信数据的地方。被留住的消息编号记在微信私有目录的一个文本文件里，用来给它们加记号。
- **撤回动画。** `Recall` 听同一个方法，找到那一行，看消息有没有被留住（被这里或者别的模块），决定演“吹走”还是“吹走 → 提示 → 拼回来”。
- **发消息。** `Send` 在每一帧画之前看一眼聊天列表。第一次露面、是你自己发的、而且是几秒之内刚建的那一行，在它被画出来之前先藏住，拍一张，用粒子拼出来，拼好的那一刻再把真的亮出来。

源码地图：

| 位置 | 里面是什么 |
|---|---|
| `src/dev/xiao/stardust/` | 模块本体：`Main`（入口）、`ChatBar`、`Popups`、`TabGlass`、`Vanish`、`AntiRecall`、`Recall`、`Send`、`Dust`、`Rows`、`Tune`，以及开发用的小工具（`Probe`、`Trace`、`Peek`、`DustCheck`、`ShaderCheck`） |
| `src/dev/xiao/stardust/tabbar/` | 悬浮底栏，取自 liuran001/WeChat-LiquidGlass（MIT） |
| `engine/dev/xiao/stardust/` | 液态玻璃引擎（Java 移植，出处见许可说明） |
| `stubs/` | 编译时用的 Xposed 接口替身 |

代码注释是中文。`engine/` 里有些注释提到的设计笔记和电脑上的测试不在这个仓库里。

## 已知的限制

- 弹出界面后面的玻璃用的是弹出那一刻拍的一张页面截图，不是实时画面。
- 微信完全自己画的那种对话框能铺上玻璃面板，但里面的按钮形状改不了。
- 有些行的内容不走普通的视图绘制，普通重画拍出来可能不全（`send.deep` 就是给这种情况准备的）。
- 防撤回和撤回动画要用到微信解析通知的那个方法：装了 WeKit 就读它找好的名字，没装就用在 8.0.78 上核对过的名字。换了微信版本又没装 WeKit，这两样可能不生效（消息照常被撤回）。
- 防撤回只搬了 WeKit 的基本做法：自己撤回的消息不保留；被留住的消息只在聊天里加记号，不改聊天列表里的预览。

## 致谢与许可

Stardust 以 [GNU 通用公共许可证第 3 版（GPL-3.0）](LICENSE) 开源。

**防撤回来自 WeKit。** [`AntiRecall.java`](src/dev/xiao/stardust/AntiRecall.java) 是 [Ujhhgtg/WeKit](https://github.com/Ujhhgtg/WeKit)（GPL-3.0）里 `AntiMessageRecall.kt` 的 Java 移植：拦撤回的办法、气泡变淡的程度、小标的颜色和位置规则都是它的。改了哪些地方写在那个文件的开头和 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 里。WeKit 是 GPL-3.0，所以本项目整体也是 GPL-3.0。想要完整的微信增强功能，请直接用 WeKit。

另外还有照下面这些项目写的代码（它们的许可都与 GPL-3.0 兼容）——取了什么、改了什么，同样写在 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，许可全文在 [`licenses/`](licenses/)：

- [Ujhhgtg/WeKit](https://github.com/Ujhhgtg/WeKit) —— GPL-3.0（防撤回）
- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)、[Kyant0/Shapes](https://github.com/Kyant0/Shapes) —— Apache-2.0
- [Abdullajon1881/LiquidGlass](https://github.com/Abdullajon1881/LiquidGlass) —— Apache-2.0
- [QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView) —— MIT
- [iyinchao/liquid-glass-studio](https://github.com/iyinchao/liquid-glass-studio) —— MIT
- [liuran001/WeChat-LiquidGlass](https://github.com/liuran001/WeChat-LiquidGlass) —— MIT

只参考了样子、没有用代码的：Telegram 的 `ThanosEffect`（消散的观感）。

## 免责声明

本项目仅供学习和个人使用。它在运行时修改第三方应用的外观，这可能违反该应用的服务条款；使用它带来的任何后果（包括账号受限）由使用者自己承担。“微信”是腾讯公司的商标。软件按“原样”提供，不附带任何担保。
