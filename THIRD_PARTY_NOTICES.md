# Third-party notices / 第三方出处说明

Stardust as a whole is licensed under the GNU General Public License, version 3 (see `LICENSE`), because it contains a port of GPL-3.0 code from WeKit (section 7). The Apache-2.0 and MIT parts listed below keep their own notices and are used here under the terms those licences allow.

星尘整体以 GPL-3.0 开源（见 `LICENSE`），因为里面有一份从 WeKit 移植来的 GPL-3.0 代码（第 7 节）。下面列出的 Apache-2.0 和 MIT 部分各自的声明照旧保留。

None of the projects below is pulled in as a dependency. The parts that were needed were rewritten in Java inside this repository (shader text and a few formulas are taken verbatim). This file says where each part comes from and what was changed, as the licences require. Full licence texts are in `licenses/`.

下面这些项目都没有作为依赖引入，要用的部分是用 Java 重写进本仓库的（着色器文本和少数算式是照搬的）。本文件写明每一部分的出处和改动；许可全文在 `licenses/`。

---

## 1. Kyant0/AndroidLiquidGlass

- https://github.com/Kyant0/AndroidLiquidGlass — commit `e09a0cb`, library version 2.0.2
- Apache License 2.0, Copyright 2025 Kyant (`licenses/Apache-2.0.txt`). The project has no NOTICE file.

| File in `engine/dev/xiao/stardust/` | Derived from | How |
|---|---|---|
| `GlassShaders.java` | `backdrop/…/internal/Shaders.kt`; catalog `InteractiveHighlight.kt`, `ProgressiveBlurContent.kt` | Shader text copied (SDF, refraction, refraction with dispersion, default / ambient / interactive highlight, progressive-blur mask). Changes listed below. |
| `GlassSurface.java` | `DrawBackdropModifier.kt`, `BackdropEffectScope.kt`, `effects/*.kt`, `highlight/*.kt`, `shadow/*.kt`, `backdrops/LayerBackdrop.kt`, `internal/InverseLayerScope.kt` | Rewritten in Java: draw order, padding rules, effect chain, highlight / shadow / inner shadow and their defaults. |
| `GlassMath.java` | `effects/ColorFilter.kt`, `effects/Blur.kt`, `effects/Lens.kt`, `highlight/HighlightModifier.kt`, `shadow/ShadowModifier.kt`; catalog `AdaptiveLuminanceGlassContent.kt` | Rewritten in Java: colour matrices, padding, luminance formulas. |
| `GlassSource.java`, `GlassScene.java`, `GlassFill.java` | `Backdrop.kt`, `backdrops/*.kt`, `LayerBackdropModifier.kt` | Rewritten in Java: the kinds of "what is behind the glass". |
| `GlassView.java` | layout of the catalog app | Reference only, no code copied. |
| `GlassRecipeMath.java`, `GlassRecipes.java` | catalog `DialogContent.kt`, `ProgressiveBlurContent.kt`, `AdaptiveLuminanceGlassContent.kt`, `ControlCenterContent.kt`, `ScrollContainerContent.kt`, `LiquidBottomTabs.kt`, `ProgressConverter.kt` | Rewritten in Java: sizes, colours, effect parameters and animation formulas of those panels. |
| `GlassControlMath.java` | catalog `LiquidButton.kt`, `LiquidToggle.kt`, `LiquidSlider.kt`, `LiquidBottomTabs.kt`, `LiquidBottomTab.kt`, `InteractiveHighlight.kt`, `DampedDragAnimation.kt`, `ProgressConverter.kt` | Rewritten in Java: constant tables and conversion formulas of the four controls. |
| `GlassTouch.java` | catalog `DragGestureInspector.kt`, `InteractiveHighlight.kt`, `DampedDragAnimation.kt`, `LiquidToggle.kt`, `LiquidSlider.kt` | Rewritten in Java: drag gesture, interactive highlight, damped drag. |
| `GlassBlob.java`, `GlassBlobMath.java`, `GlassSheen.java`, `GlassSheenMath.java` | via `GlassShaders.java` (`ROUNDED_RECT_SDF`, `LENS_BODY`) and `GlassControlMath.java` | The SDF, guarded gradient, `circleMap` and refraction lines are copied from `GlassShaders.java`. The rest comes from projects 4 and 5. |

The velocity estimate in `GlassTouch` (quadratic fit over the last 100 ms, at most 20 samples) follows the approach of Jetpack Compose's `VelocityTracker` (The Android Open Source Project, Apache-2.0); it was written separately in Java.

**Changes to the shader text** (apart from these the statements are unchanged):

1. Three divide-by-zero guards, taken from project 3: added `safeSign` and `safeNormalize`; the normalisation in `gradSdRoundedRect` and the two `normalize` calls in the refraction now use the guarded form.
2. Three `smoothstep(high, low, x)` calls with reversed edges were rewritten as `1.0 - smoothstep(low, high, x)` (one in the interactive highlight, two in the progressive-blur mask). The two forms are equal point by point; the original form is undefined by the GLSL specification.
3. `MASK_UP` (a mask that fades the other way) is not from the original; it is derived from the original mask.

Files in `src/dev/xiao/stardust/` (`Looks`, `Pieces`, `ChatBar`, `Popups`, `TabGlass`, `Volume`, …) only call this engine and reuse its recipes.

## 2. Kyant0/Shapes

- https://github.com/Kyant0/Shapes — `io.github.kyant0:shapes` 1.2.1 (source jar)
- Apache License 2.0 (as declared in the published pom; author Kyant). No NOTICE file, no copyright header in the sources.

| File | Derived from | How |
|---|---|---|
| `engine/…/GlassShape.java` | `ContinuousCurvatureRoundedRectangleCornerBuilder.kt`, `RoundedRectangleOutline.kt`; the radius-clamping lines of `RoundedRectangle.kt`, `Capsule.kt`, `UnevenRoundedRectangle.kt` | Ported line by line to Java: the ten control points of a corner, how four corners are joined, when to fall back to a rectangle or plain arcs. Formulas, order of operations and constants are unchanged. |

Changes: Kotlin to Java; the path is first written into a `float` array and then into `android.graphics.Path`; control points are written into a reused array; three additions that are not in the original (`contains`, a `Fill` drawable, entry points that take a top-left offset).

## 3. QmDeve/AndroidLiquidGlassView

- https://github.com/QmDeve/AndroidLiquidGlassView — commit `d4238c5`
- MIT. Copyright ©️ 2025-2026 Donny Yang (repository `LICENSE`); Copyright (c) 2025 QmDeve (shader file header). `licenses/MIT-QmDeve-AndroidLiquidGlassView.txt`

| File | What was taken |
|---|---|
| `engine/…/GlassShaders.java` | `core/src/main/res/raw/liquidglass_effect.agsl` lines 71–100 and 137–139: the three divide-by-zero guards mentioned above, copied. |
| `engine/…/GlassScene.java`, `GlassSurface.java` | The idea only: record the views behind the glass into a separate `RenderNode`, apply a `RenderEffect` to that node, draw it onto the glass. No code copied. |

## 4. Abdullajon1881/LiquidGlass

- https://github.com/Abdullajon1881/LiquidGlass — commit `72ad05c`
- Apache License 2.0, Copyright 2026 LiquidGlass contributors. No NOTICE file.

| File | Derived from | How |
|---|---|---|
| `engine/…/GlassBlobMath.java` (shader text `AGSL`), `GlassBlob.java` | `liquidglass-core/…/LiquidGlassShaders.kt` (`smin`, `sceneSd`, `sceneNormal`); `GlassShapePacker.kt` | Adapted: smooth union of several rounded rectangles, "park unused slots far away", the combined normal. |

Changes: the original uses uniform arrays and a constant-bound `for` loop, here four shapes are written out without arrays or loops; the normal is not a central difference but each shape's gradient blended with the same weights as `smin`, so a single shape renders exactly like the plain refraction.

## 5. iyinchao/liquid-glass-studio

- https://github.com/iyinchao/liquid-glass-studio
- MIT, Copyright (c) 2024 Charles Yin. `licenses/MIT-iyinchao-liquid-glass-studio.txt`

| File | What was taken |
|---|---|
| `engine/…/GlassBlobMath.java` | The smooth-union `smin` is the same expression as in its `src/shaders/lib/sdf.glsl` (lines 120–124). |
| `engine/…/GlassSheenMath.java`, `GlassSheen.java` | The Fresnel, glare and dark-edge formulas were adapted from `src/shaders/fragment-main.glsl` (rewritten, not copied; the header of `GlassSheenMath` lists the differences). |

## 6. liuran001/WeChat-LiquidGlass

- https://github.com/liuran001/WeChat-LiquidGlass — version 0.2.3
- MIT, Copyright (c) 2026 liuran001. `licenses/MIT-liuran001-WeChat-LiquidGlass.txt` (a copy also sits next to the code).

Everything in `src/dev/xiao/stardust/tabbar/` except `LiquidGlassModule.java` is taken from that project as published. Changes: the package name; QQ support removed from `HostApp`. `LiquidGlassModule.java` was rewritten, because the original targets the modern libxposed API and this module uses the classic one — it re-creates the original hook entry points on top of the classic API.

The comments in those files are the upstream author's. They say that the droplet's drag behaviour and spring parameters follow KernelSU's floating bottom bar (which in turn builds on Kyant's library) and that the installer is ported from an earlier module for another app. That lineage is passed on here as upstream describes it.

## 7. Ujhhgtg/WeKit — anti-recall / 防撤回

- https://github.com/Ujhhgtg/WeKit — commit `b22aa570`
- GNU General Public License, version 3 (`LICENSE` in this repository is the same text). Copyright (C) the WeKit contributors.

| File | Derived from | How |
|---|---|---|
| `src/dev/xiao/stardust/AntiRecall.java` | `app/src/main/java/dev/ujhhgtg/wekit/features/items/chat/AntiMessageRecall.kt` | Ported to Java. Taken from WeKit: intercepting the recall by blanking `.sysmsg.$type` in the result of WeChat's system-notice parser; keeping a record of which messages were recalled; dimming the bubble to alpha 0.4; a badge outside the bubble, bottom-aligned, 4 dp away (right of an incoming message, left of an outgoing one); the four badge colours (`#C62828` / `#FFCDD2` light, `#EF9A9A` / `#3E1C1C` dark). |
| `src/dev/xiao/stardust/Recall.java` | the same file | Only the hook point is shared (the same parser method; its obfuscated name is read from WeKit's cache when WeKit is installed). The animation code is original. |

Changes from the WeKit original (2026-12-04):

1. Kotlin rewritten in Java; no dependency on WeKit's DexKit resolver, database access or settings UI.
2. Whether a recall is your own is decided from the notice text ("You recalled a message" / “你撤回了一条消息”) instead of a database lookup. Your own recalls are never kept; WeKit's "keep my own recalls too" option was not ported.
3. The badge is a drawable on the row's overlay (it does not take part in WeChat's layout) showing the character “撤”, 22 dp instead of WeKit's 28 dp icon view.
4. No hook on WeChat's "bind a row" method: the marks are refreshed by the chat-list watcher in `Send.java` whenever the rows change.
5. The record is a plain text file (one message id per line, at most 5000) in WeChat's private files directory, instead of MMKV.
6. When WeKit is installed as well, each recall is handled by whichever module sees it first; this module leaves a notice alone if its type has already been blanked.

以上六点是相对 WeKit 原版的改动（GPL 要求写明）。防撤回的做法、标记方式归功于 WeKit 的作者们。

---

## Referenced, no code used / 只参考、没有用代码

- **Telegram for Android — `ThanosEffect`**: the look and timing of the dissolve were modelled on it. `Dust.java` was written from scratch (its own shaders, its own particle formula).

## Xposed API stubs

`stubs/de/robv/android/xposed/` contains signature-only stand-ins for the classic Xposed API, written for this project so that it can be compiled without downloading the API jar. They contain no implementation and are not packaged into the APK.
