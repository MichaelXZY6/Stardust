package dev.xiao.stardust;

/**
 * 液态玻璃每一项“省”的开关。每项一个静态布尔；关掉 = 走这一项改之前的画法，供真机上前后逐像素比对和分项计时。
 * 这个类只有算数和拼字符串，不碰安卓的类（电脑上的测试直接编它：tools/glasstest）。
 *
 * 用法：
 *   GlassFlags.parse("effectCache=off,inner=off"); // 样板页按启动参数 --es glassflags "…" 调；没提到的保持原样
 *   GlassFlags.parse("all=off");                 // 全部回到改之前
 *   GlassFlags.parse("all=on,highlight=off,body=off");   // 从左到右依次生效（all=on 连默认关着的 highlight、body 也打开）
 *   GlassFlags.describe()                        // "effectCache=on,inner=on,…"，打日志用
 *   GlassFlags.stats()                           // 上次调用以来各种“重画 / 重录”各发生了几次（找“静止时谁在出帧”用），读完清零
 *   **先设开关、再建界面。** 界面已经在了再改，要让每块玻璃的宿主重画一遍（GlassSurface.flagsChanged()，parse 改了东西时自己会调——
 *   由 GlassSurface 在类加载时把 onChange 挂上）。
 *
 * 开关（默认值在括号里）：
 *   effectCache（开） 加完效果的底图留在一张只做缓存的层里（只包效果节点，大小 = 玻璃外接框各外扩 1 像素）：整窗重画时，没变的玻璃
 *                     不再重跑“调色 → 模糊 → 折射”，只贴一张图。这台手机上系统自己不留这张图（开工卡/液态玻璃/性能/00 结论 1）。逐像素不变：
 *                     只在“贴这张图”和“直接画效果节点”保证取到同样像素的摆法下才当缓存用，别的时候（以及底图每帧都在变的那几帧）
 *                     这一层只是原样把效果节点画出去（见 GlassSurface.keptMode）。
 *   inner（开）       内阴影模糊好的结果同样留一张（四周各多 1 像素），透明度挪到外面那一层。逐像素不变。
 *   oneClip（开）     一块玻璃从头到尾只开一次形状裁剪（原来主体、front、亮边、内阴影各裁一次）。逐像素不变。
 *                     走新入口（draw / open…close / GlassView / GlassButton / GlassTabs）的才生效；还在用 drawBack / drawFront 的地方照旧。
 *   push（开）        不轮询、不追帧：位置变化靠通知（滚动、排版、玻璃自己的设置方法、GlassView 自己的位移缩放），
 *                     通知来了只盯几帧；重力感应、亮度采样只在看得见时工作。关 = 每帧每块都量一遍 + 追帧。
 *   props（开）       没有夹着内容的玻璃（draw(c)、没有孩子的 GlassView）整块录进自己的节点，位移缩放走节点属性；
 *                     只改位置 / 亮边角度这类设置不再让宿主视图重录。逐像素不变。
 *   trackCache（开）  轨道层 / 标签栏副本层参数没变不重录。开关在这里，读它的是 GlassTouch.Kept.same()（GlassToggle / GlassSlider / GlassTabs 共用）。
 *   childClip（开）   GlassView 没有孩子时不为孩子开裁剪。逐像素不变。
 *   cull（开）        屏外剔除加一段滞回（出去的线比回来的线远），停在线上的玻璃不反复销毁重建离屏层。只影响窗口外面看不见的那一段。
 *   sceneCache（开）  底板整块套了模糊（GlassScene.setContentEffect(效果, true)，控制中心背后那层微糊）时，模糊好的整块内容留一张：
 *                     上屏、每块玻璃取景都贴这一张，不再各自把整块底板重糊一遍。底板里的东西在动的那几帧不留。逐像素不变。
 *   highlight（**关**）亮边画进自己的层、相加混合挂在层上。00 第三节第 2 项：轮廓那一圈可能差 ±1 级，要作者点头，所以默认关着；
 *                     留这个开关是给主控在真机上截图比对用的，比出来为零再改默认值。
 *   body（**关**）    裁决第 3 条：整个玻璃体（底图、着色、表面色、内容 / 子视图、onFront）进一张按形状裁剪的离屏层（原版 DrawBackdropModifier.kt:254-258
 *                     就是这样），亮边、内阴影盖在它上面。轮廓那一圈抗锯齿像素和现在的画法不一样（先合成再裁，对先裁再合成），
 *                     玻璃自己在缩放时里面的内容是贴图缩放，所以要作者点头，默认关着。只在 oneClip 开着、走新入口
 *                     （draw / open…close）的地方生效；内容要画到 glass.content(c) 给的那张画布上。
 *   panelLayer（开） 第三轮（性能/06 修法 1）：**不取底图、有孩子、放在滚动容器里**的 GlassView（设置面板的分组卡片）
 *                     留成一张硬件层（状态条胶囊、输入胶囊、输入条这些不在滚动容器里的不留；自己或祖先在缩放时也不留；
 *                     条件见 GlassMath.cardLayer，GlassView.layerCard 可以指定）。连续曲率的形状裁剪没有“内框”，卡片里每一行都要渲染线程在处理器上另画一张裁剪蒙版再上传，
 *                     一滚动位置一变就全部重画；留成层以后层里的坐标不变，滚动只是挪这张图。孩子变了（开关在动、行按下）层照常跟着重渲。
 *                     层落在整数像素、1:1 贴回时最多差 1 级（深色、浅色、带滑块都比过，见 性能/06 第七节）；动画中停在小数像素时是贴图插值，
 *                     字边会软一点（要主控定）；取底图的玻璃不留（底图要跟着背后变）。
 *   softTail（开）    第三轮：GlassSurface.tailUniformsChanged()——只换接在最后那段自定义着色器的 uniform 时，前面的调色 / 模糊 / 折射
 *                     效果对象照旧用，只重建最后那一节，并且不让宿主重录（只让窗口出一帧）。关 = 和 tailChanged() 一样整条重建、宿主重画。
 *   sheetStill（开） 第四轮（性能/06 第八节第 1 条）：设置面板拉起 / 收回时，背后的主界面留成一张图（GlassScene.pose），动画只改这张图的
 *                     缩放、圆角、模糊半径（半径照原来的曲线连续变）；模糊好的结果再留一张，停稳后屏幕和面板玻璃都只贴图。
 *                     停稳后主界面里有东西变照样跟着重录。关 = 每帧在主界面上改缩放、圆角、新建整屏模糊（改之前）。
 *   orbCalm（开）    第四轮（第二拨第 7 条）：吉祥物没人碰、没在说话、没在办事时，续帧从每秒 120 帧降到 60 帧（MascotView）。
 *   tabsLayer（开）  第四轮：分段控件（GlassTabs）静止的选中块录进一张层，滚动时它的裁剪蒙版不再每帧重画（底板没进：照卡片的办法进层轮廓会亮，见 性能/06 第八节）。
 *   bubbleLayer（开）第五轮（性能/06 第九节）：新主界面列表里离视口不远的对话气泡，阴影 + 底 + SHEEN 录进气泡自己的一张显卡层（ChatBubble.keep），
 *                     滚动时屏幕和取底图的玻璃都只贴这张图，不再每帧在处理器上重画阴影、带尾巴形状的蒙版。停稳时和直接画只差取整（±1 级）。
 *   rowCull（开）    第五轮：新主界面列表（ChatMainList）里离视口超过半屏的行不录进列表的显示列表——视图照旧在、照旧排版、读屏照旧找得到，
 *                     只是渲染线程每帧不用再把一百多行过一遍。看得见的范围里一个像素不变。
 *   orbWake（开）    第五轮第二段（第三拨第 13 条）：窗口里有东西在滚动（ViewTreeObserver 的滚动回调，手指一拖列表就到），吉祥物两秒内不降帧，
 *                     照每秒 120 帧续；两秒没再滚回到 orbCalm。只管 orbCalm 开着的时候，长相不变。
 *
 *   blobLean（开）   第五步（主控）：融合玻璃（GlassBlob）加过第 5 块、但这一帧看得见的不超过四块时，挂四块那支着色器（GlassBlob.pick）。
 *                     关 = 加过第 5 块就一直用八块那支。长相不变，只省显卡。
 *
 * 名字照开工卡“主控补的裁决”第 1、2、3 条：effectCache、oneClip、body。
 */
final class GlassFlags {
    static boolean effectCache = true, inner = true, oneClip = true, push = true, props = true,
            trackCache = true, childClip = true, cull = true, sceneCache = true;
    static boolean highlight, body;
    static boolean panelLayer = true, softTail = true;
    static boolean sheetStill = true, orbCalm = true, tabsLayer = true;
    static boolean bubbleLayer = true, rowCull = true;
    static boolean orbWake = true;
    static boolean blobLean = true;

    /** 开关被 parse 改动之后要做的事（GlassSurface 挂上“让所有玻璃重画”）。 */
    static Runnable onChange;

    static final String[] NAMES = {"effectCache", "inner", "oneClip", "push", "props", "trackCache", "childClip", "cull", "sceneCache",
            "highlight", "body", "panelLayer", "softTail",
            "sheetStill", "orbCalm", "tabsLayer", "bubbleLayer", "rowCull", "orbWake", "blobLean"};

    /**
     * 计数的下标：硬重画（宿主重录）、软更新（只动玻璃自己的节点）、底图重录、追帧、整块节点重录、成品层重录、
     * 成品层改成“原样画出去”的次数（底图连着几帧在变，或者现在的摆法贴图不保证逐像素一样）、只换 tail 的 uniform 的软更新（softTail）。
     */
    static final int HARD = 0, SOFT = 1, BACKDROP = 2, CHASE = 3, OUTER = 4, KEPT = 5, BYPASS = 6, TAIL = 7;
    private static final String[] COUNT_NAMES = {"hard", "soft", "backdrop", "chase", "outer", "kept", "bypass", "tail"};
    private static final int[] COUNTS = new int[COUNT_NAMES.length];

    private GlassFlags() {
    }

    static void count(int what) {
        COUNTS[what]++;
    }

    /** "hard=3 soft=120 backdrop=120 chase=0 outer=0 kept=0 bypass=0"；读完清零。 */
    static String stats() {
        StringBuilder sb = new StringBuilder(64);
        for (int i = 0; i < COUNTS.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(COUNT_NAMES[i]).append('=').append(COUNTS[i]);
            COUNTS[i] = 0;
        }
        return sb.toString();
    }

    static boolean get(String name) {
        switch (name) {
            case "effectCache": return effectCache;
            case "inner": return inner;
            case "oneClip": return oneClip;
            case "push": return push;
            case "props": return props;
            case "trackCache": return trackCache;
            case "childClip": return childClip;
            case "cull": return cull;
            case "sceneCache": return sceneCache;
            case "highlight": return highlight;
            case "body": return body;
            case "panelLayer": return panelLayer;
            case "softTail": return softTail;
            case "sheetStill": return sheetStill;
            case "orbCalm": return orbCalm;
            case "tabsLayer": return tabsLayer;
            case "bubbleLayer": return bubbleLayer;
            case "rowCull": return rowCull;
            case "orbWake": return orbWake;
            case "blobLean": return blobLean;
            default: return false;
        }
    }

    private static boolean set(String name, boolean on) {
        switch (name) {
            case "effectCache": effectCache = on; return true;
            case "inner": inner = on; return true;
            case "oneClip": oneClip = on; return true;
            case "push": push = on; return true;
            case "props": props = on; return true;
            case "trackCache": trackCache = on; return true;
            case "childClip": childClip = on; return true;
            case "cull": cull = on; return true;
            case "sceneCache": sceneCache = on; return true;
            case "highlight": highlight = on; return true;
            case "body": body = on; return true;
            case "panelLayer": panelLayer = on; return true;
            case "softTail": softTail = on; return true;
            case "sheetStill": sheetStill = on; return true;
            case "orbCalm": orbCalm = on; return true;
            case "tabsLayer": tabsLayer = on; return true;
            case "bubbleLayer": bubbleLayer = on; return true;
            case "rowCull": rowCull = on; return true;
            case "orbWake": orbWake = on; return true;
            case "blobLean": blobLean = on; return true;
            default: return false;
        }
    }

    /**
     * 按 "名字=on|off,名字=on|off" 设开关（大小写不论；on / off 也认 1 / 0、true / false；只写名字 = on）。
     * "all=off" 把所有开关都关掉（= 改之前的画法），"all=on" 全开（含默认关着的 highlight、body），"default" 回到默认值。
     * 不认识的名字、值跳过。返回设完之后的 describe()；不认识的那些跟在后面：" unknown: xxx"。
     */
    static String parse(String spec) {
        StringBuilder unknown = null;
        boolean touched = false;
        if (spec != null) {
            for (String part : spec.replaceAll("\\s*=\\s*", "=").split("[,;\\s]+")) {
                if (part.isEmpty()) continue;
                final int eq = part.indexOf('=');
                final String key = (eq < 0 ? part : part.substring(0, eq)).trim();
                final String value = eq < 0 ? "on" : part.substring(eq + 1).trim().toLowerCase(java.util.Locale.ROOT);
                final boolean on = value.equals("on") || value.equals("1") || value.equals("true") || value.equals("yes");
                final boolean off = value.equals("off") || value.equals("0") || value.equals("false") || value.equals("no");
                boolean ok = false;
                if (key.equalsIgnoreCase("default")) {
                    reset();
                    ok = true;
                } else if (on || off) {
                    if (key.equalsIgnoreCase("all")) {
                        for (String n : NAMES) set(n, on);
                        ok = true;
                    } else {
                        for (String n : NAMES) {
                            if (n.equalsIgnoreCase(key)) ok = set(n, on);
                        }
                    }
                }
                if (ok) {
                    touched = true;
                } else {
                    if (unknown == null) unknown = new StringBuilder(" unknown:");
                    unknown.append(' ').append(part);
                }
            }
        }
        if (touched && onChange != null) onChange.run();
        return unknown == null ? describe() : describe() + unknown;
    }

    /** 回到默认值（不调 onChange）。 */
    static void reset() {
        for (String n : NAMES) set(n, !n.equals("highlight") && !n.equals("body"));
    }

    static String describe() {
        StringBuilder sb = new StringBuilder(128);
        for (int i = 0; i < NAMES.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(NAMES[i]).append('=').append(get(NAMES[i]) ? "on" : "off");
        }
        return sb.toString();
    }
}
