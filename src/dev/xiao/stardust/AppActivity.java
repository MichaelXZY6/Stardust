package dev.xiao.stardust;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 星尘自己的界面（桌面上的那个图标）。模块真正干活是在微信里（Entry），这里只做四件事：
 *   开场      黑屏里夜空亮起来，“星尘”两个字由粒子拼出来（用的就是微信里发消息那套粒子），底下一颗玻璃键“进入”
 *   效果展示  “玻璃”页：几颗能拖、会融合的水珠，加一条缩小版的输入栏；“粒子”页：一段假的聊天，点消息碎掉、发消息拼出来、撤回再拼回来
 *   检查      模块在微信里生效没有、微信版本、有没有会打架的别的模块和怎么解决，几个存得住的开关（AppCheck）
 *   声明      免责、隐私、许可和致谢（AppAbout）
 * 第一次打开时，开场之后先走一遍引导（AppGuide）：亲手试玻璃和粒子，然后借 root 把模块激活进微信；走完以后不再出现。
 * 用到的玻璃、粒子全是模块里那一套引擎，没有另写一份“演示用”的。四页由底下一条玻璃底栏切换。署名水印“MichaelXZY6”在背景和右上角。
 *
 * 摆法照引擎的规矩：底板（GlassScene）里放背景和各页的内容，玻璃（底栏、各页自己的玻璃）放在底板外面当兄弟。
 */
public final class AppActivity extends Activity {
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    static final int ACCENT = 0xFF8B7BFF, GOLD = 0xFFFFD27A, INK = 0xF2FFFFFF, INK2 = 0xA6FFFFFF, INK3 = 0x66FFFFFF;
    static final int OK = 0xFF34D399, WARN = 0xFFFFB347, BAD = 0xFFFF6B6B;
    private static final float HEADER_DP = 56f, TAB_DP = 52f, TAB_PILL_DP = 116f, TAB_GAP_DP = 8f, TAB_BOTTOM_DP = 14f;
    private static final String[] TABS = {"玻璃", "粒子", "检查", "声明"};
    private static final String[] TITLES = {"液态玻璃", "粒子", "安装检查", "声明"};

    /** 一页：content 进底板（底栏的玻璃会折射到它）；glass 是这一页自己的玻璃层，放在底板外面，可以没有。 */
    static class Page {
        View content, glass;

        void shown() {}

        void hidden() {}
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Page[] pages = new Page[TABS.length];
    private FrameLayout root, pagesBox, overlay, header, intro;
    private GlassScene scene;
    private AppBackdrop backdrop;
    private GlassBlob tabs, enter;
    private AppGuide guide;
    private TextView title;
    private int current = -1;
    private boolean built, tabsShown, left;
    int insetTop, insetBottom;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Main.app = getApplicationContext();
        Ui.sync(this);
        Ui.dark = true;                     // 这个界面只有深色一种样子
        Ui.bg = 0xFF05060B;
        Ui.surface = 0xFF1A1B24;
        Ui.ink = INK;
        Ui.ink2 = INK2;
        Main.speed();
        final Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setNavigationBarContrastEnforced(false);
        w.setStatusBarContrastEnforced(false);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.bg);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            final Insets s = in.getInsets(WindowInsets.Type.systemBars());
            if (!built && v.getWidth() > 0) {
                built = true;
                insetTop = s.top;
                insetBottom = s.bottom;
                build();
            }
            return in;
        });
        root.post(() -> {
            if (built || isFinishing()) return;
            built = true;
            final WindowInsets in = root.getRootWindowInsets();
            if (in != null) {
                final Insets s = in.getInsets(WindowInsets.Type.systemBars());
                insetTop = s.top;
                insetBottom = s.bottom;
            }
            build();
        });
    }

    /** 各页内容上面要让出多少（状态栏 + 标题那一条）、下面要让出多少（底栏 + 导航条）。 */
    int top() {
        return insetTop + Ui.dp(HEADER_DP);
    }

    int bottom() {
        return insetBottom + Ui.dp(TAB_BOTTOM_DP + TAB_DP + 14f);
    }

    GlassScene scene() {
        return scene;
    }

    private void build() {
        scene = new GlassScene(this);
        scene.setBaseColor(Ui.bg);
        backdrop = new AppBackdrop(this);
        scene.addView(backdrop, new FrameLayout.LayoutParams(MATCH, MATCH));
        pagesBox = new FrameLayout(this);
        pagesBox.setAlpha(0f);
        scene.addView(pagesBox, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(scene, new FrameLayout.LayoutParams(MATCH, MATCH));
        overlay = new FrameLayout(this);
        root.addView(overlay, new FrameLayout.LayoutParams(MATCH, MATCH));

        // 顶上：左边这一页的名字，右边署名
        header = new FrameLayout(this);
        header.setAlpha(0f);
        title = text(this, 22f, INK, true);
        final FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.START);
        tp.leftMargin = Ui.dp(24f);
        tp.bottomMargin = Ui.dp(12f);
        header.addView(title, tp);
        final TextView sign = text(this, 11f, Ui.alpha(GOLD, 0.8f), false);
        sign.setText("✦ " + AppBackdrop.MARK);
        sign.setLetterSpacing(0.12f);
        final FrameLayout.LayoutParams sg = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.END);
        sg.rightMargin = Ui.dp(24f);
        sg.bottomMargin = Ui.dp(17f);
        header.addView(sign, sg);
        root.addView(header, new FrameLayout.LayoutParams(MATCH, top()));

        pages[0] = AppGlass.build(this);
        pages[1] = AppDust.build(this);
        pages[2] = AppCheck.build(this);
        pages[3] = AppAbout.build(this);
        for (Page p : pages) {
            p.content.setVisibility(View.GONE);
            pagesBox.addView(p.content, new FrameLayout.LayoutParams(MATCH, MATCH));
            if (p.glass != null) {
                p.glass.setVisibility(View.GONE);
                overlay.addView(p.glass, new FrameLayout.LayoutParams(MATCH, MATCH));
            }
        }

        tabs = buildTabs();
        final int area = insetBottom + Ui.dp(TAB_BOTTOM_DP + TAB_DP + 60f);
        root.addView(tabs, new FrameLayout.LayoutParams(MATCH, area, Gravity.BOTTOM));

        intro();
    }

    // ------------------------------------------------------------------ 底栏

    private GlassBlob buildTabs() {
        final GlassBlob b = new GlassBlob(this, scene);
        b.snapMerge(Ui.dpf(TAB_GAP_DP));
        for (int i = 0; i < TABS.length; i++) {
            b.add(0f, 0f, 1f, 1f, 0.5f);
            b.sheen(i, GlassSheen.GLASS);
            final int at = i;
            b.onTap(i, () -> select(at));
        }
        b.onLayout((blob, w, h) -> placeTabs(true));
        b.onContent(new TabInk());
        return b;
    }

    private float tabY() {
        return tabs.getHeight() - insetBottom - Ui.dpf(TAB_BOTTOM_DP) - Ui.dpf(TAB_DP) / 2f;
    }

    /** 四块排成一排居中：选中的那块是带字的胶囊，其余是圆。snap = 直接到位，否则弹过去（旁边几块被挤开、半路会融一下）。 */
    private void placeTabs(boolean snap) {
        final float circle = Ui.dpf(TAB_DP), pill = Ui.dpf(TAB_PILL_DP), gap = Ui.dpf(TAB_GAP_DP);
        final float cy = tabY();
        float x = (tabs.getWidth() - (pill + (TABS.length - 1) * circle + (TABS.length - 1) * gap)) / 2f;
        for (int i = 0; i < TABS.length; i++) {
            final float wi = i == Math.max(0, current) ? pill : circle;
            final float cx = x + wi / 2f;
            if (!tabsShown) {
                tabs.snap(i, cx, cy, wi, circle, circle / 2f).hide(i, tabs.getWidth() / 2f, tabs.getHeight() + circle);
            } else if (snap) {
                tabs.snap(i, cx, cy, wi, circle, circle / 2f);
            } else {
                tabs.place(i, cx, cy, wi, circle, circle / 2f);
            }
            tabs.fill(i, i == current ? ACCENT : GlassRecipeMath.barContainer(true), i == current ? GlassBlobMath.TINT_ALPHA : 1f);
            x += wi + gap;
        }
    }

    private void revealTabs() {
        if (tabsShown) return;
        tabsShown = true;
        final float circle = Ui.dpf(TAB_DP), pill = Ui.dpf(TAB_PILL_DP), gap = Ui.dpf(TAB_GAP_DP);
        final float cy = tabY();
        float x = (tabs.getWidth() - (pill + (TABS.length - 1) * circle + (TABS.length - 1) * gap)) / 2f;
        for (int i = 0; i < TABS.length; i++) {
            final float wi = i == Math.max(0, current) ? pill : circle;
            final float cx = x + wi / 2f;
            final int at = i;
            main.postDelayed(() -> tabs.show(at, tabs.getWidth() / 2f, tabs.getHeight() + circle).place(at, cx, cy, wi, circle, circle / 2f), 90L * i);
            x += wi + gap;
        }
    }

    private void select(int i) {
        if (i == current || i < 0 || i >= pages.length) return;
        final Page old = current >= 0 ? pages[current] : null, now = pages[i];
        current = i;
        if (old != null) {
            old.hidden();
            final View oc = old.content;
            oc.animate().cancel();
            oc.animate().alpha(0f).setDuration(120L).withEndAction(() -> oc.setVisibility(View.GONE)).start();
            if (old.glass != null) old.glass.setVisibility(View.GONE);
        }
        title.setText(TITLES[i]);
        now.content.animate().cancel();
        now.content.setVisibility(View.VISIBLE);
        now.content.setAlpha(0f);
        now.content.setTranslationY(Ui.dpf(18f));
        now.content.animate().alpha(1f).translationY(0f).setDuration(260L).setStartDelay(old == null ? 0L : 100L).start();
        if (now.glass != null) now.glass.setVisibility(View.VISIBLE);
        now.shown();
        if (tabsShown) placeTabs(false);
    }

    /** 底栏上的图标和字：跟着每一块这一帧的位置和大小走。 */
    private final class TabInk implements GlassBlob.Painter {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG);

        TabInk() {
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setStrokeWidth(Ui.dpf(2f));
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setTextSize(Ui.dpf(14f));
        }

        @Override
        public void paint(Canvas c, GlassBlob b) {
            final float circle = Ui.dpf(TAB_DP), pill = Ui.dpf(TAB_PILL_DP);
            for (int i = 0; i < TABS.length; i++) {
                if (!b.visible(i)) continue;
                final float grow = clamp01((b.baseWidth(i) - circle) / (pill - circle));
                final float k = clamp01(b.halfHeight(i) / (circle / 2f));
                if (k < 0.2f) continue;
                final float cy = b.y(i), ix = b.x(i) - grow * Ui.dpf(25f);
                final int col = Ui.alpha(i == current ? 0xFFFFFFFF : INK2, k);
                line.setColor(col);
                dot.setColor(col);
                icon(c, i, ix, cy, Ui.dpf(9f) * k);
                if (grow > 0.35f) {
                    label.setColor(Ui.alpha(0xFFFFFFFF, clamp01((grow - 0.35f) / 0.5f)));
                    c.drawText(TABS[i], ix + Ui.dpf(17f), cy + label.getTextSize() * 0.36f, label);
                }
            }
        }

        private void icon(Canvas c, int which, float x, float y, float s) {
            switch (which) {
                case 0:                             // 玻璃：一颗水珠，左上一道高光
                    c.drawCircle(x, y, s, line);
                    c.drawArc(x - s * 0.55f, y - s * 0.55f, x + s * 0.55f, y + s * 0.55f, 190f, 75f, false, line);
                    break;
                case 1:                             // 粒子：一把散开的点
                    c.drawCircle(x - s * 0.75f, y + s * 0.1f, s * 0.42f, dot);
                    c.drawCircle(x - s * 0.05f, y - s * 0.35f, s * 0.30f, dot);
                    c.drawCircle(x + s * 0.15f, y + s * 0.6f, s * 0.20f, dot);
                    c.drawCircle(x + s * 0.6f, y + s * 0.05f, s * 0.22f, dot);
                    c.drawCircle(x + s * 1.0f, y - s * 0.6f, s * 0.14f, dot);
                    break;
                case 2:                             // 检查：一个勾
                    c.drawLine(x - s * 0.8f, y, x - s * 0.2f, y + s * 0.6f, line);
                    c.drawLine(x - s * 0.2f, y + s * 0.6f, x + s * 0.85f, y - s * 0.6f, line);
                    break;
                default:                            // 声明：圆圈里一个 i
                    c.drawCircle(x, y, s, line);
                    c.drawCircle(x, y - s * 0.45f, Ui.dpf(1.3f), dot);
                    c.drawLine(x, y - s * 0.05f, x, y + s * 0.5f, line);
                    break;
            }
        }
    }

    // ------------------------------------------------------------------ 开场

    private void intro() {
        intro = new FrameLayout(this);
        final ColorDrawable black = new ColorDrawable(0xFF000000);
        intro.setBackground(black);
        intro.setClickable(true);
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        final TextView name = text(this, 84f, 0xFFFFFFFF, true);
        name.setText("星尘");
        name.setLetterSpacing(0.08f);
        name.setVisibility(View.INVISIBLE);
        final TextView sub = text(this, 15f, INK, false);
        sub.setText("S T A R D U S T");
        sub.setLetterSpacing(0.35f);
        final TextView tag = text(this, 14f, INK2, false);
        tag.setText("液态玻璃 · 粒子 · 防撤回");
        final TextView by = text(this, 12f, Ui.alpha(GOLD, 0.9f), false);
        by.setText("✦  by " + AppBackdrop.MARK + "  ✦");
        by.setLetterSpacing(0.16f);
        col.addView(name, new LinearLayout.LayoutParams(WRAP, WRAP));
        col.addView(sub, lp(WRAP, WRAP, 6f));
        col.addView(tag, lp(WRAP, WRAP, 18f));
        col.addView(by, lp(WRAP, WRAP, 14f));
        final FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER);
        cp.bottomMargin = Ui.dp(90f);
        intro.addView(col, cp);
        for (View v : new View[]{sub, tag, by}) v.setAlpha(0f);
        root.addView(intro, new FrameLayout.LayoutParams(MATCH, MATCH));

        // “进入”：一颗玻璃键，从屏幕下面长出来
        enter = new GlassBlob(this, scene);
        enter.add(0f, 0f, 1f, 1f, 0.5f);
        enter.fill(0, ACCENT, GlassBlobMath.TINT_ALPHA).sheen(0, GlassSheen.GLASS);
        final float[] home = new float[2];
        enter.onLayout((b, w, h) -> {
            home[0] = w / 2f;
            home[1] = h - insetBottom - Ui.dpf(120f);
            b.snap(0, home[0], home[1], Ui.dpf(168f), Ui.dpf(56f), Ui.dpf(28f)).hide(0, home[0], h + Ui.dpf(60f));
        });
        final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(0xFFFFFFFF);
        ink.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ink.setTextSize(Ui.dpf(17f));
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setLetterSpacing(0.3f);
        enter.onContent((c, b) -> {
            if (!b.visible(0)) return;
            final float k = clamp01(b.baseWidth(0) / Ui.dpf(168f));
            if (k < 0.5f) return;
            ink.setAlpha(Math.round(255f * clamp01((k - 0.5f) / 0.4f)));
            c.drawText("进 入", b.x(0), b.y(0) + ink.getTextSize() * 0.36f, ink);
        });
        enter.onTap(0, this::leave);
        root.addView(enter, new FrameLayout.LayoutParams(MATCH, MATCH));

        backdrop.energy(0f);
        backdrop.words(0.45f);
        // 夜空亮起来
        main.postDelayed(() -> {
            final ValueAnimator a = ValueAnimator.ofFloat(0f, 1f).setDuration(2000L);
            a.addUpdateListener(an -> {
                final float f = (float) an.getAnimatedValue();
                black.setAlpha(Math.round(255f * (1f - f)));
                backdrop.energy(f);
            });
            a.start();
        }, 250L);
        // “星尘”由粒子拼出来
        final Runnable[] shown = new Runnable[1];
        shown[0] = () -> {
            if (name.getVisibility() == View.VISIBLE || left) return;
            name.setVisibility(View.VISIBLE);
            sub.animate().alpha(1f).setDuration(500L).start();
            tag.animate().alpha(1f).setDuration(500L).setStartDelay(250L).start();
            by.animate().alpha(1f).setDuration(600L).setStartDelay(500L).start();
            main.postDelayed(() -> {
                if (!left) enter.show(0, home[0], enter.getHeight() + Ui.dpf(60f)).place(0, home[0], home[1], Ui.dpf(168f), Ui.dpf(56f), Ui.dpf(28f));
            }, 700L);
        };
        main.postDelayed(() -> {
            if (left || name.getWidth() <= 0) {
                shown[0].run();
                return;
            }
            name.getPaint().setShader(new LinearGradient(0f, 0f, name.getWidth(), name.getHeight(),
                    new int[]{0xFFFFFFFF, 0xFFE9E4FF, GOLD}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            final Bitmap bmp = Dust.shot(name);
            final int[] at = new int[2];
            name.getLocationOnScreen(at);
            if (Dust.play(name, bmp, at[0], at[1], Dust.IN, null, shown[0], 0.75f, 4.2f, true) == null) shown[0].run();
            main.postDelayed(shown[0], 5000L);        // 粒子没放成（显卡那条路起不来）：到点直接显示
        }, 800L);
        intro.setOnClickListener(v -> shown[0].run());    // 等不及：点一下屏幕，字直接出来
    }

    /** 点了“进入”：名字碎成星尘吹走，露出四页。 */
    private void leave() {
        if (left) return;
        left = true;
        final LinearLayout col = (LinearLayout) intro.getChildAt(0);
        final View name = col.getChildAt(0);
        if (name.getVisibility() == View.VISIBLE && name.getWidth() > 0) {
            final Bitmap bmp = Dust.shot(name);
            final int[] at = new int[2];
            name.getLocationOnScreen(at);
            name.setVisibility(View.INVISIBLE);
            Dust.play(name, bmp, at[0], at[1], Dust.OUT, null, null);
        }
        for (int i = 1; i < col.getChildCount(); i++) col.getChildAt(i).animate().alpha(0f).setDuration(260L).start();
        enter.hide(0, enter.getWidth() / 2f, enter.getHeight() + Ui.dpf(60f));
        backdrop.energy(1f);
        main.postDelayed(() -> {
            root.removeView(intro);
            if (AppGuide.needed(this)) {            // 第一次打开：先走一遍引导，走完再进四页
                guide = new AppGuide(this, root, () -> {
                    guide = null;
                    enterMain();
                });
                guide.start();
            } else {
                enterMain();
            }
        }, 520L);
        main.postDelayed(() -> root.removeView(enter), 1600L);
    }

    /** 背景大字的浓淡：1 = 原样，越小越淡。 */
    void words(float v) {
        if (backdrop != null) backdrop.words(v);
    }

    private void enterMain() {
        words(1f);
        header.animate().alpha(1f).setDuration(400L).start();
        pagesBox.animate().alpha(1f).setDuration(400L).start();
        select(0);
        revealTabs();
    }

    /** “检查”页里的“重新引导”：忘掉“已经走过”，整个界面重开一遍。 */
    void guideAgain() {
        AppGuide.forget(this);
        recreate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (backdrop != null) backdrop.run(true);
        if (current >= 0) pages[current].shown();
        if (guide != null) guide.resumed();
    }

    @Override
    protected void onPause() {
        if (backdrop != null) backdrop.run(false);
        super.onPause();
    }

    // ------------------------------------------------------------------ 各页共用的小件

    static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    static TextView text(Context c, float sp, int color, boolean bold) {
        final TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(bold ? Typeface.create(Typeface.DEFAULT, Typeface.BOLD) : Typeface.DEFAULT);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 一段正文：行距松一点。 */
    static TextView body(Context c, String s, int color) {
        final TextView t = text(c, 14f, color, false);
        t.setText(s);
        t.setLineSpacing(Ui.dpf(5f), 1f);
        return t;
    }

    static GradientDrawable round(int color, float radiusDp) {
        final GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Ui.dpf(radiusDp));
        return g;
    }

    /** 一颗小的文字键（不是玻璃：放在底板里的东西，按下时暗一下）。 */
    static TextView chip(Context c, String label, Runnable onClick) {
        final TextView t = text(c, 13f, INK, false);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(14f), Ui.dp(8f), Ui.dp(14f), Ui.dp(8f));
        final GradientDrawable g = round(0x24FFFFFF, 18f);
        g.setStroke(Ui.dp(1f), 0x33FFFFFF);
        t.setBackground(g);
        t.setOnClickListener(v -> {
            v.animate().cancel();
            v.setAlpha(0.5f);
            v.animate().alpha(1f).setDuration(220L).start();
            onClick.run();
        });
        return t;
    }

    /** 一张半透明的圆角卡片（竖排）。 */
    static LinearLayout card(Context c) {
        final LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(Ui.dp(18f), Ui.dp(16f), Ui.dp(18f), Ui.dp(16f));
        final GradientDrawable g = round(0x1FFFFFFF, 22f);
        g.setStroke(Ui.dp(1f), 0x1FFFFFFF);
        l.setBackground(g);
        return l;
    }

    static LinearLayout.LayoutParams lp(int w, int h, float topDp) {
        final LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = Ui.dp(topDp);
        return p;
    }
}
