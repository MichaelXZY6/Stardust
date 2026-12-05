package dev.xiao.stardust;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Picture;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.view.Choreographer;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.WeakHashMap;

/**
 * 粒子消散：一块画面碎成一粒一粒的，从左往右被风吹走、淡掉（灭霸响指那种）。样子和节奏参照 Telegram 的 ThanosEffect，代码是自己写的。
 *
 * 用法（主线程）：
 *   Dust.play(窗口里随便一个视图, 位图, 屏幕上的 x, y, Dust.OUT, 跟着谁走或 null, 回调)   这张图在那个位置碎掉、吹走
 *   Dust.play(…, Dust.IN, …)                                                         从散开的样子飞回来、拼成这张图
 *   Dust.shot(view) / Dust.hard(view, 透明度)                                         把视图现在的样子拍成图
 *   Dust.deep(view, 回调)                                                             用显卡那条路拍（藏着的、自己画字的也拍得到）
 *   什么时候放、放哪一块，是 Vanish（删除类）、Recall（撤回）和 Send（发消息）在管；这里只管“放”。
 *
 * 做法：
 *   - 把那块画面拍成一张图，按 cell × cell 像素切成小格，一格一粒。每一粒在显卡上算自己现在在哪（顶点着色器里的一条式子：
 *     出发时刻按从左到右排、带一点乱；出发后先被吹向右上，再慢慢飘高、打着小旋、缩小、淡掉）。
 *   - 位置是时间的直接函数，不是一步步累加的，所以“倒着放”就是原路飞回来，一粒不差——重组用的就是这个。
 *   - 没出发的粒子正好拼回原图（一粒就是原图上那一小格），所以特效接手的那一帧看不出跳变。
 *   - 画在盖在窗口最上面的一张透明画布上（TextureView + 自己的 GL 线程），不挡触摸；没有特效在放的时候整张画布拿掉，什么都不占。
 */
final class Dust {
    private Dust() {}

    static final String VERT = "#version 300 es\n"
            + "precision highp float;\n"
            + "uniform vec2 uView;\n"          // 画布大小（像素）
            + "uniform vec2 uOrigin;\n"        // 那块画面左上角在画布上的位置
            + "uniform vec2 uGrid;\n"          // 横竖各多少格
            + "uniform float uCell;\n"         // 一格多少像素
            + "uniform float uTime;\n"         // 特效走到第几秒（倒着放时往回走）
            + "uniform float uLife;\n"         // 一粒从出发到消失大约多久
            + "uniform float uSweep;\n"        // 从最左一列出发到最右一列出发隔多久
            + "uniform float uSeed;\n"
            + "uniform float uDp;\n"           // 屏幕密度：速度按 dp 算，各种屏上看着一样快
            + "uniform float uSpread;\n"       // 飞多远的倍数（1 = 原样；发消息的重组用大一些，粒子从更大的一圈飞进来）
            + "flat out vec2 vCell;\n"
            + "flat out float vAge;\n"
            + "out float vAlpha;\n"
            + "float hash(vec2 p) {\n"
            + "    vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));\n"
            + "    q += dot(q, q.yzx + 33.33);\n"
            + "    return fract((q.x + q.y) * q.z);\n"
            + "}\n"
            + "void main() {\n"
            + "    float id = float(gl_VertexID);\n"
            + "    vec2 cell = vec2(mod(id, uGrid.x), floor(id / uGrid.x));\n"
            + "    vec2 n = (cell + 0.5) / uGrid;\n"
            + "    float r1 = hash(cell + uSeed);\n"
            + "    float r2 = hash(cell.yx * 1.37 + uSeed + 17.3);\n"
            + "    float r3 = hash(cell * 0.73 + uSeed * 2.1 + 5.9);\n"
            // 出发时刻：从左到右扫过去，带一点乱（Telegram：约半秒扫完，和画面多宽无关）
            + "    float t0 = uSweep * (n.x * 0.85 + r1 * 0.15);\n"
            + "    float tau = max(0.0, uTime - t0);\n"
            + "    float life = uLife * (0.5 + 0.6 * r2);\n"
            + "    float k = clamp(tau / life, 0.0, 1.0);\n"
            // 出发的方向四面八方，速度 26–52 dp/s；然后一律往上飘（65 dp/s²），左右再各带一点（Telegram 的数）
            + "    float ang = r3 * 6.2832;\n"
            + "    float speed = uDp * mix(26.0, 52.0, r1);\n"
            + "    vec2 v0 = vec2(cos(ang), sin(ang)) * speed;\n"
            + "    vec2 acc = uDp * vec2(mix(-19.0, 19.0, r2), -65.0);\n"
            + "    vec2 swirl = uDp * 2.0 * k * vec2(sin(tau * 5.3 + r1 * 6.283), cos(tau * 4.1 + r3 * 6.283));\n"
            + "    vec2 pos = uOrigin + (cell + 0.5) * uCell + (v0 * tau + 0.5 * acc * tau * tau) * uSpread + swirl;\n"
            + "    vCell = cell / uGrid;\n"
            + "    vAge = k;\n"
            + "    vAlpha = 1.0 - smoothstep(0.45, 1.0, k);\n"
            + "    gl_PointSize = uCell * mix(1.0, 0.7, k) + step(0.02, k);\n"
            + "    gl_Position = vec4(pos.x / uView.x * 2.0 - 1.0, 1.0 - pos.y / uView.y * 2.0, 0.0, 1.0);\n"
            + "}\n";

    static final String FRAG = "#version 300 es\n"
            + "precision highp float;\n"
            + "uniform sampler2D uTex;\n"
            + "uniform vec2 uGrid;\n"
            + "flat in vec2 vCell;\n"
            + "flat in float vAge;\n"
            + "in float vAlpha;\n"
            + "out vec4 o;\n"
            + "void main() {\n"
            + "    vec4 c = texture(uTex, vCell + gl_PointCoord / uGrid);\n"       // 没出发时一粒正好是原图上那一格
            + "    float d = length(gl_PointCoord - 0.5);\n"
            + "    float round = mix(1.0, smoothstep(0.5, 0.32, d), step(0.02, vAge));\n"   // 飞起来以后是圆的
            + "    o = c * (vAlpha * round);\n"
            + "}\n";

    /** 一块正在放的特效。 */
    static final class Item {
        Bitmap bmp;
        int tex;
        volatile float x, y;
        float seed, sweep, life;
        /** 飞多远的倍数。 */
        float spread = 1f;
        /** 倒着放时开头不磨蹭：一上来就看得见粒子、飞得快，越拼越慢（发消息用；不然开头有一小段粒子还是全透明的，像卡了一下）。 */
        boolean brisk;
        int cols, rows, cell;
        /** 交进来的那张图的大小；所在的画布（中途换图用）。 */
        int srcW, srcH;
        Object home;
        long startNs;
        /** 大于 0：碎掉之后，从开始算起过这么多秒飞回来。 */
        float backAt;
        /** 只放“飞回来拼好”那一半（从散开的样子开始）。 */
        boolean reverse;
        /** 拼好之后多留的帧数（等真的视图露出来再撤，不闪）。 */
        int linger;
        /** 显卡那边已经把它画出来过了（盖片可以撤了）。 */
        volatile boolean drawn;
        /** 接手那一瞬间垫在下面的原图：粒子画布要晚一两帧才出画面，这两帧由它顶着。 */
        Bitmap cover;
        /** 跟着这个视图走（列表滚了，粒子的落点跟着滚）。 */
        WeakReference<View> follow;
        float fdx, fdy;
        Runnable done;

        float total() {
            return sweep + life * 1.1f;
        }

        float backDur() {
            return total() * 0.85f;
        }

        /** 开始之后第 e 秒：特效时间走到哪了。返回负数 = 这一帧不用画（全散了，还没到回来的时候）；NaN = 放完了。 */
        float timeAt(float e) {
            final float total = total();
            if (reverse) {
                final float r = e / backDur();
                if (r >= 1f) return Float.NaN;
                if (brisk) return total * 0.9f * (1f - r) * (1f - r);
                return total * (1f - r * r * (3f - 2f * r));
            }
            if (backAt <= 0f) return e >= total ? Float.NaN : e;
            if (e < total) return e;
            final float at = Math.max(backAt, total);
            if (e < at) return -1f;
            final float r = (e - at) / backDur();
            if (r >= 1f) return Float.NaN;
            final float ease = r * r * (3f - 2f * r);
            return total * (1f - ease);
        }
    }

    /** 把一张图配成一块特效：切格、定快慢。cell = 一格几个像素（0 = 按屏幕密度和图的大小自己定）。 */
    static Item item(Bitmap src, float x, float y, float density, int cell) {
        final int w = src.getWidth(), h = src.getHeight();
        if (cell <= 0) {
            cell = Math.max(2, Math.round(density * Tune.f("dust.cell", 0.5f)));
            final float max = Tune.f("dust.max", 260000f);
            while ((float) ((w + cell - 1) / cell) * ((h + cell - 1) / cell) > max) cell++;
        }
        final Item it = new Item();
        it.srcW = w;
        it.srcH = h;
        it.cell = cell;
        it.cols = (w + cell - 1) / cell;
        it.rows = (h + cell - 1) / cell;
        if (it.cols * cell == w && it.rows * cell == h && src.getConfig() == Bitmap.Config.ARGB_8888) {
            it.bmp = src;
        } else {
            it.bmp = Bitmap.createBitmap(it.cols * cell, it.rows * cell, Bitmap.Config.ARGB_8888);
            new Canvas(it.bmp).drawBitmap(src, 0f, 0f, null);
        }
        it.x = Math.round(x);
        it.y = Math.round(y);
        it.seed = (float) (Math.random() * 97.0);
        it.sweep = Tune.f("dust.sweep", 0.52f);
        it.life = Tune.f("dust.life", 1.0f);
        return it;
    }

    // ================================================================= 显卡那一半（只在 GL 线程上用；和画在哪无关，离屏测试也用它）

    static final class Gl {
        private int prog, vao;
        private int uView, uOrigin, uGrid, uCell, uTime, uLife, uSweep, uSeed, uDp, uSpread, uTex;

        boolean init() {
            final int vs = compile(GLES30.GL_VERTEX_SHADER, VERT), fs = compile(GLES30.GL_FRAGMENT_SHADER, FRAG);
            if (vs == 0 || fs == 0) return false;
            prog = GLES30.glCreateProgram();
            GLES30.glAttachShader(prog, vs);
            GLES30.glAttachShader(prog, fs);
            GLES30.glLinkProgram(prog);
            final int[] ok = new int[1];
            GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, ok, 0);
            if (ok[0] == 0) {
                Main.w("dust: link failed: " + GLES30.glGetProgramInfoLog(prog));
                return false;
            }
            uView = GLES30.glGetUniformLocation(prog, "uView");
            uOrigin = GLES30.glGetUniformLocation(prog, "uOrigin");
            uGrid = GLES30.glGetUniformLocation(prog, "uGrid");
            uCell = GLES30.glGetUniformLocation(prog, "uCell");
            uTime = GLES30.glGetUniformLocation(prog, "uTime");
            uLife = GLES30.glGetUniformLocation(prog, "uLife");
            uSweep = GLES30.glGetUniformLocation(prog, "uSweep");
            uSeed = GLES30.glGetUniformLocation(prog, "uSeed");
            uDp = GLES30.glGetUniformLocation(prog, "uDp");
            uSpread = GLES30.glGetUniformLocation(prog, "uSpread");
            uTex = GLES30.glGetUniformLocation(prog, "uTex");
            final int[] v = new int[1];
            GLES30.glGenVertexArrays(1, v, 0);
            vao = v[0];
            return true;
        }

        private static int compile(int type, String src) {
            final int s = GLES30.glCreateShader(type);
            GLES30.glShaderSource(s, src);
            GLES30.glCompileShader(s);
            final int[] ok = new int[1];
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
            if (ok[0] == 0) {
                Main.w("dust: shader rejected: " + GLES30.glGetShaderInfoLog(s));
                return 0;
            }
            return s;
        }

        void upload(Item it) {
            final int[] t = new int[1];
            GLES30.glGenTextures(1, t, 0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0]);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, it.bmp, 0);
            it.tex = t[0];
        }

        void free(Item it) {
            if (it.tex != 0) GLES30.glDeleteTextures(1, new int[]{it.tex}, 0);
            it.tex = 0;
        }

        void begin(int w, int h) {
            GLES30.glViewport(0, 0, w, h);
            GLES30.glClearColor(0f, 0f, 0f, 0f);
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
            GLES30.glEnable(GLES30.GL_BLEND);
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA);      // 位图是预乘过透明度的
            GLES30.glUseProgram(prog);
            GLES30.glBindVertexArray(vao);
            GLES30.glUniform2f(uView, w, h);
        }

        void draw(Item it, float t, float density) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, it.tex);
            GLES30.glUniform1i(uTex, 0);
            GLES30.glUniform2f(uOrigin, it.x, it.y);
            GLES30.glUniform2f(uGrid, it.cols, it.rows);
            GLES30.glUniform1f(uCell, it.cell);
            GLES30.glUniform1f(uTime, t);
            GLES30.glUniform1f(uLife, it.life);
            GLES30.glUniform1f(uSweep, it.sweep);
            GLES30.glUniform1f(uSeed, it.seed);
            GLES30.glUniform1f(uDp, density);
            GLES30.glUniform1f(uSpread, it.spread);
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, it.cols * it.rows);
        }
    }

    /** 一套 EGL：给一张 SurfaceTexture 就画到它上面；给 null 就开一块离屏的（测试用）。 */
    static final class Egl {
        EGLDisplay display = EGL14.EGL_NO_DISPLAY;
        EGLContext context = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;

        boolean open(SurfaceTexture st, int w, int h) {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            final int[] ver = new int[2];
            if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) return false;
            final int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                    EGL14.EGL_SURFACE_TYPE, st != null ? EGL14.EGL_WINDOW_BIT : EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
            final EGLConfig[] cfg = new EGLConfig[1];
            final int[] n = new int[1];
            if (!EGL14.eglChooseConfig(display, attr, 0, cfg, 0, 1, n, 0) || n[0] == 0) return false;
            context = EGL14.eglCreateContext(display, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
            if (context == null || context == EGL14.EGL_NO_CONTEXT) return false;
            surface = st != null ? EGL14.eglCreateWindowSurface(display, cfg[0], st, new int[]{EGL14.EGL_NONE}, 0)
                    : EGL14.eglCreatePbufferSurface(display, cfg[0], new int[]{EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE}, 0);
            if (surface == null || surface == EGL14.EGL_NO_SURFACE) return false;
            return EGL14.eglMakeCurrent(display, surface, surface, context);
        }

        void swap() {
            EGL14.eglSwapBuffers(display, surface);
        }

        /**
         * 把这一份画布的上下文切成“当前”。几扇窗各有一份画布、共用一条 GL 线程；一份画布关掉时会把“当前”清空，
         * 这时候别的画布要是不重新切回来，后面画什么都是白画（照样出帧，屏幕上什么都没有）。所以每次动手前都切一下。
         */
        boolean current() {
            return display != EGL14.EGL_NO_DISPLAY && surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context);
        }

        void close() {
            if (display == EGL14.EGL_NO_DISPLAY) return;
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
            display = EGL14.EGL_NO_DISPLAY;
            context = EGL14.EGL_NO_CONTEXT;
            surface = EGL14.EGL_NO_SURFACE;
        }
    }

    // ================================================================= 盖在窗口上的那张画布

    private static final WeakHashMap<View, Stage> STAGES = new WeakHashMap<>();
    private static int told;
    private static HandlerThread thread;
    private static Handler gl;
    /** 主线程的把手。用到才建：离屏测试那种后台进程里没有主线程。 */
    private static final class Main_ {
        static final Handler H = new Handler(Looper.getMainLooper());
    }

    private static Handler glHandler() {
        if (thread == null) {
            thread = new HandlerThread("stardust-dust");
            thread.start();
            gl = new Handler(thread.getLooper());
        }
        return gl;
    }

    /** 垫在粒子画布下面的一层：把还没被粒子接手的原图原样画着。 */
    private static final class Cover extends View {
        final ArrayList<Item> items = new ArrayList<>();
        boolean wasHidden;                  // 这扇窗被别的页面盖住过（或者画布是在它被盖着的时候建的）

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != VISIBLE) wasHidden = true;
        }

        Cover(android.content.Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas c) {
            for (int i = 0; i < items.size(); i++) {
                final Item it = items.get(i);
                if (it.cover != null && !it.cover.isRecycled()) c.drawBitmap(it.cover, it.x, it.y, null);
            }
        }
    }

    /** 一扇窗上的画布和它的 GL。有特效在放（或者被叫着预备）才存在。 */
    private static final class Stage implements TextureView.SurfaceTextureListener, Choreographer.FrameCallback, ViewTreeObserver.OnPreDrawListener {
        final ViewGroup decor;
        final TextureView view;
        final Cover cover;
        final float density;
        final ArrayList<Item> waiting = new ArrayList<>();      // 主线程交过来、画布还没好时先存着
        final ArrayList<Item> following = new ArrayList<>();    // 主线程：要跟着视图走的
        final int[] a = new int[2], b = new int[2];
        long holdUntil;                                         // 主线程：没东西放也先别拆（预备着）
        boolean gone;
        // 以下只在 GL 线程上碰
        final ArrayList<Item> items = new ArrayList<>();
        final Egl egl = new Egl();
        final Gl g = new Gl();
        boolean ready, failed, ticking, closed;
        int w, h;
        volatile boolean lost;                                  // 画布被系统收走过：这一份不能再用
        int swaps, shown;                                       // 记录用：GL 交了几帧 / 真上屏了几帧
        volatile int beats;                                     // 记录用：这段时间里应用的主线程走了几帧（它卡住时这个数不涨）
        long worstGapMs, lastBeatAt;
        boolean beating;
        final Choreographer.FrameCallback beat = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long t) {
                final long now = android.os.SystemClock.uptimeMillis();
                if (lastBeatAt != 0L) worstGapMs = Math.max(worstGapMs, now - lastBeatAt);
                lastBeatAt = now;
                beats++;
                if (!gone && !following.isEmpty()) Choreographer.getInstance().postFrameCallback(this);
                else beating = false;
            }
        };

        Stage(ViewGroup decor) {
            this.decor = decor;
            density = decor.getResources().getDisplayMetrics().density;
            final FrameLayout.LayoutParams full = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            cover = new Cover(decor.getContext());
            cover.setElevation(999f * density);
            decor.addView(cover, full);
            view = new TextureView(decor.getContext());
            view.setOpaque(false);
            view.setClickable(false);
            view.setFocusable(false);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            view.setSurfaceTextureListener(this);
            view.setElevation(1000f * density);
            decor.addView(view, new FrameLayout.LayoutParams(full));
            decor.getViewTreeObserver().addOnPreDrawListener(this);
            if (decor.getWindowVisibility() != View.VISIBLE) cover.wasHidden = true;
        }

        /**
         * 这一份画布还能不能用。聊天页被相册、名片、转账那些页面盖住再回来之后，原来那块画布照样“出帧”，可一帧都不上屏：
         * 2026-12-04 录屏里看到的——发图回到聊天，那一行藏了一秒多，屏幕上一粒粒子都没有，然后整张图直接蹦出来。
         * 所以窗口被盖过、或者画布被系统收走过，就算它坏了，下次要用时重建一份。
         */
        boolean stale() {
            return gone || lost || cover.wasHidden;
        }

        void add(Item it) {
            if (it.cover != null) {
                cover.items.add(it);
                cover.invalidate();
            }
            it.home = this;
            if (it.follow != null) following.add(it);
            if (!beating && it.follow != null) {
                beating = true;
                lastBeatAt = 0L;
                worstGapMs = 0L;
                Choreographer.getInstance().postFrameCallback(beat);
            }
            synchronized (waiting) {
                waiting.add(it);
            }
            glHandler().post(this::pump);
        }

        /** 每一帧画之前：跟着视图走的那些，位置对一下。 */
        @Override
        public boolean onPreDraw() {
            if (following.isEmpty()) return true;
            decor.getLocationOnScreen(b);
            boolean moved = false;
            for (int i = 0; i < following.size(); i++) {
                final Item it = following.get(i);
                final View f = it.follow.get();
                if (f == null || !f.isAttachedToWindow()) continue;
                f.getLocationOnScreen(a);
                final float nx = a[0] - b[0] + it.fdx, ny = a[1] - b[1] + it.fdy;
                if (nx != it.x || ny != it.y) {
                    it.x = nx;
                    it.y = ny;
                    moved = true;
                }
            }
            if (moved && !cover.items.isEmpty()) cover.invalidate();
            return true;
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
            glHandler().post(() -> {
                w = width;
                h = height;
                ready = egl.open(st, width, height) && g.init();
                failed = !ready;
                if (failed) Main.w("dust: no GL here, effects are skipped");
                else Main.i("dust: stage ready " + width + "x" + height);
                pump();
            });
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
            glHandler().post(() -> {
                w = width;
                h = height;
            });
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            lost = true;
            glHandler().post(this::shut);
            return false;                    // 等 GL 线程收拾完再放
        }

        /** 主线程：粒子画布换上新的一帧了。已经画进这一帧的，盖片撤掉。 */
        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture st) {
            shown++;
            if (cover.items.isEmpty()) return;
            boolean any = false;
            for (int i = cover.items.size() - 1; i >= 0; i--) {
                final Item it = cover.items.get(i);
                if (it.drawn) {
                    cover.items.remove(i);
                    it.cover = null;
                    any = true;
                }
            }
            if (any) cover.invalidate();
        }

        /** GL 线程：这一块还在飞，把它的图换成新拍的一张（见 Dust.refresh）。 */
        void reload(Item it, Bitmap src) {
            try {
                if (closed || !ready || it.tex == 0 || !egl.current()) return;
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, it.tex);
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, src);
            } catch (Throwable t) {
                Main.w("dust: cannot swap the picture: " + t);
            } finally {
                src.recycle();
            }
        }

        /** GL 线程：把新交来的收进来，开始出帧。 */
        void pump() {
            if (closed) return;
            if (failed) {
                // 画不了：直接当作放完了，该恢复的恢复
                synchronized (waiting) {
                    for (int i = 0; i < waiting.size(); i++) finish(waiting.get(i));
                    waiting.clear();
                }
                Main_.H.post(this::remove);
                return;
            }
            if (!ready || !egl.current()) return;
            synchronized (waiting) {
                for (int i = 0; i < waiting.size(); i++) {
                    final Item it = waiting.get(i);
                    g.upload(it);
                    it.bmp = null;
                    it.startNs = 0L;
                    items.add(it);
                }
                waiting.clear();
            }
            if (!ticking && !items.isEmpty()) {
                ticking = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override
        public void doFrame(long now) {
            ticking = false;
            if (closed || !ready) return;
            egl.current();
            g.begin(w, h);
            for (int i = items.size() - 1; i >= 0; i--) {
                final Item it = items.get(i);
                if (it.startNs == 0L) it.startNs = now;
                final float t = it.timeAt((now - it.startNs) / 1e9f);
                if (Float.isNaN(t)) {
                    if (it.reverse && it.linger < 4) {
                        // 拼好了：先告诉外面把真的视图亮出来，自己再多站几帧，两边重在一起看不出交接
                        if (it.linger++ == 0) finish(it);
                        g.draw(it, 0f, density);
                        continue;
                    }
                    g.free(it);
                    items.remove(i);
                    if (Tune.f("dust.log", 1f) > 0.5f && told++ < 200) {
                        final int sw = swaps, sh = shown, be = beats;
                        final long gap = worstGapMs;
                        Main_.H.post(() -> Main.i("dust: one piece done (" + (it.reverse ? "assembled" : "blown away") + "), canvas has drawn " + sw + " frame(s), " + sh + " reached the screen; the app's own thread ran " + be + " frame(s) meanwhile, longest stall " + gap + " ms"));
                    }
                    if (!it.reverse) finish(it);
                    Main_.H.post(() -> forget(it));
                } else if (t >= 0f) {
                    g.draw(it, t, density);
                    it.drawn = true;
                }
            }
            egl.swap();
            swaps++;
            if (!items.isEmpty()) {
                ticking = true;
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                Main_.H.post(this::idle);
            }
        }

        void finish(Item it) {
            if (it.done != null) Main_.H.post(it.done);
        }

        /** 主线程：这一块放完了，不用再跟、不用再盖。 */
        void forget(Item it) {
            following.remove(it);
            if (cover.items.remove(it)) cover.invalidate();
            it.cover = null;
        }

        /** 主线程：没东西放了。不在预备期就拆掉，在的话到点再看。 */
        void idle() {
            if (gone) return;
            synchronized (waiting) {
                if (!waiting.isEmpty()) return;
            }
            final long left = holdUntil - android.os.SystemClock.uptimeMillis();
            if (left > 0) {
                Main_.H.postDelayed(this::idleCheck, left + 30);
                return;
            }
            remove();
        }

        void idleCheck() {
            glHandler().post(() -> {
                if (!closed && items.isEmpty() && !ticking) Main_.H.post(this::idle);
            });
        }

        /** 主线程：画布从窗口上拿掉（随后系统会来收 SurfaceTexture，GL 那边跟着关）。 */
        void remove() {
            if (gone) return;
            gone = true;
            if (STAGES.get(decor) == this) STAGES.remove(decor);
            try {
                decor.getViewTreeObserver().removeOnPreDrawListener(this);
            } catch (Throwable ignored) {
            }
            if (view.getParent() == decor) decor.removeView(view);
            if (cover.getParent() == decor) decor.removeView(cover);
            cover.items.clear();
            following.clear();
            glHandler().post(this::shut);
        }

        void shut() {
            if (closed) return;
            closed = true;
            egl.current();
            for (int i = 0; i < items.size(); i++) {
                g.free(items.get(i));
                if (!(items.get(i).reverse && items.get(i).linger > 0)) finish(items.get(i));
            }
            items.clear();
            egl.close();
            final SurfaceTexture st = view.getSurfaceTexture();
            if (st != null && !view.isAttachedToWindow()) st.release();
        }
    }

    private static Stage stage(View anchor) {
        if (anchor == null || !anchor.isAttachedToWindow()) return null;
        final View root = anchor.getRootView();
        if (!(root instanceof ViewGroup)) return null;
        Stage s = STAGES.get(root);
        if (s != null && s.stale() && !s.gone) {
            Main.i("dust: the canvas on this window went stale (window was covered: " + s.cover.wasHidden + ", surface taken away: " + s.lost + "), rebuilding");
            s.remove();
        }
        if (s == null || s.gone) {
            if (root.getWindowVisibility() != View.VISIBLE) return null;      // 窗口不在屏幕上：现在建了也是坏的，等它回来再建
            s = new Stage((ViewGroup) root);
            STAGES.put(root, s);
        }
        return s;
    }

    // ================================================================= 对外

    static final int OUT = 0, IN = 1;

    static boolean on() {
        return Tune.f("dust", 1f) > 0.5f;
    }

    /** 把一个视图现在的样子拍成一张显卡里的图（很快，不读回内存；透明的地方还是透明的）。alpha 小于 1 = 整体按这个透明度拍。拍不了返回 null。 */
    static Bitmap hard(View v, float alpha) {
        final int w = v.getWidth(), h = v.getHeight();
        if (w <= 0 || h <= 0) return null;
        try {
            final Picture p = new Picture();
            final Canvas c = p.beginRecording(w, h);
            if (alpha < 0.995f) c.saveLayerAlpha(0f, 0f, w, h, Math.round(alpha * 255f));
            v.draw(c);
            if (alpha < 0.995f) c.restore();
            p.endRecording();
            return Bitmap.createBitmap(p, w, h, Bitmap.Config.HARDWARE);
        } catch (Throwable t) {
            Main.w("dust: cannot snapshot " + v.getClass().getName() + ": " + t);
            return null;
        }
    }

    /** 从显卡里的图上切一块出来，读回内存（可以再往上画）。 */
    static Bitmap soft(Bitmap hw, int l, int t, int r, int b) {
        if (hw == null || hw.isRecycled()) return null;
        l = Math.max(0, l);
        t = Math.max(0, t);
        r = Math.min(hw.getWidth(), r);
        b = Math.min(hw.getHeight(), b);
        if (r - l <= 0 || b - t <= 0) return null;
        try {
            if (l == 0 && t == 0 && r == hw.getWidth() && b == hw.getHeight()) return hw.copy(Bitmap.Config.ARGB_8888, true);
            try {
                final Bitmap part = Bitmap.createBitmap(hw, l, t, r - l, b - t);
                final Bitmap out = part.copy(Bitmap.Config.ARGB_8888, true);
                if (part != hw) part.recycle();
                if (out != null) return out;
            } catch (Throwable ignored) {
            }
            final Bitmap all = hw.copy(Bitmap.Config.ARGB_8888, false);
            final Bitmap out = Bitmap.createBitmap(all, l, t, r - l, b - t).copy(Bitmap.Config.ARGB_8888, true);
            all.recycle();
            return out;
        } catch (Throwable e) {
            Main.w("dust: cannot read snapshot back: " + e);
            return null;
        }
    }

    /** 把一个视图现在的样子拍成内存里的图。 */
    static Bitmap shot(View v, float alpha) {
        final Bitmap hw = hard(v, alpha);
        if (hw == null) return null;
        final Bitmap sw = soft(hw, 0, 0, hw.getWidth(), hw.getHeight());
        hw.recycle();
        return sw;
    }

    static Bitmap shot(View v) {
        return shot(v, 1f);
    }

    /** 拍好了叫一声。 */
    interface Got {
        void got(Bitmap b);
    }

    /**
     * 照“真画面是怎么画出来的”把一个视图拍下来：开一块离屏的画面，让它用显卡那条路画一遍，再读回内存。
     * 和 shot() 的区别：shot() 是让视图往一张普通画布上重画，有些应用自己画的字、用显卡图层的东西重画不出来；这里走的是它平时上屏的同一条路。
     * 视图正被藏着（setTransitionAlpha(0)）也照样拍得到。异步：一两帧之内在主线程回来；拍不了回 null（调的人自己退回 shot()）。
     */
    static void deep(final View v, final Got cb) {
        final int w = v.getWidth(), h = v.getHeight();
        if (w <= 0 || h <= 0) {
            cb.got(null);
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        final boolean[] over = {false};
        android.media.ImageReader reader = null;
        try {
            final android.media.ImageReader r = reader = android.media.ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 1);
            final Runnable giveUp = () -> {
                if (over[0]) return;
                over[0] = true;
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
                cb.got(null);
            };
            r.setOnImageAvailableListener(rd -> {
                if (over[0]) return;
                over[0] = true;
                main.removeCallbacks(giveUp);
                Bitmap out = null;
                try (android.media.Image img = rd.acquireLatestImage()) {
                    if (img != null) {
                        final android.media.Image.Plane pl = img.getPlanes()[0];
                        final java.nio.ByteBuffer buf = pl.getBuffer();
                        final int stride = pl.getRowStride();
                        if (pl.getPixelStride() == 4) {
                            if (stride == w * 4) {
                                out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                                out.copyPixelsFromBuffer(buf);
                            } else {
                                // 每一行后面带着补齐的字节：整块搬进一张宽一点的图，再把要的那一块切出来
                                final Bitmap wide = Bitmap.createBitmap(stride / 4, h, Bitmap.Config.ARGB_8888);
                                final java.nio.ByteBuffer full = java.nio.ByteBuffer.allocate(stride * h);
                                buf.get(full.array(), 0, Math.min(buf.remaining(), stride * h));
                                wide.copyPixelsFromBuffer(full);
                                out = Bitmap.createBitmap(wide, 0, 0, w, h);
                                if (out != wide) wide.recycle();
                            }
                        }
                    }
                } catch (Throwable t) {
                    Main.w("dust: cannot read the off-screen picture back: " + t);
                    out = null;
                }
                try {
                    rd.close();
                } catch (Throwable ignored) {
                }
                cb.got(out);
            }, main);
            final android.view.Surface s = r.getSurface();
            final Canvas c = s.lockHardwareCanvas();
            try {
                c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
                v.draw(c);
            } finally {
                s.unlockCanvasAndPost(c);
            }
            main.postDelayed(giveUp, 400);
        } catch (Throwable t) {
            Main.w("dust: cannot take the off-screen picture of " + v.getClass().getName() + ": " + t);
            if (!over[0]) {
                over[0] = true;
                try {
                    if (reader != null) reader.close();
                } catch (Throwable ignored) {
                }
                cb.got(null);
            }
        }
    }

    /** 这张图上有东西的地方占多少（0..1，隔几个像素抽一个看）。拍出来几乎是空的就不值得演。 */
    static float filled(Bitmap b) {
        if (b == null || b.isRecycled() || b.getConfig() == Bitmap.Config.HARDWARE) return 0f;
        final int w = b.getWidth(), h = b.getHeight(), step = Math.max(1, Math.min(w, h) / 48);
        int n = 0, hit = 0;
        final int[] line = new int[w];
        for (int y = step / 2; y < h; y += step) {
            b.getPixels(line, 0, w, 0, y, w, 1);
            for (int x = step / 2; x < w; x += step) {
                n++;
                if ((line[x] >>> 24) > 24) hit++;
            }
        }
        return n == 0 ? 0f : (float) hit / n;
    }

    /** 先把画布备好（点了“删除”、等确认的那一会儿），真要放的时候不用等它起来。 */
    static void warm(View anchor, long ms) {
        if (!on()) return;
        final Stage s = stage(anchor);
        if (s == null) return;
        s.holdUntil = Math.max(s.holdUntil, android.os.SystemClock.uptimeMillis() + ms);
        Main_.H.postDelayed(s::idleCheck, ms + 60);     // 备着却一直没用上的：到点拆掉，不在窗口上白留一层
    }

    /**
     * 在 anchor 所在的窗口上放一块：位图的左上角在屏幕上的 (sx, sy)。
     * mode：OUT = 碎掉吹走；IN = 从散开的样子飞回来拼好。
     * follow 不为空 = 位置跟着这个视图走（它滚到哪粒子跟到哪）。done 在主线程上调（OUT：全散完；IN：拼好的那一刻）。
     * OUT 的时候会先在原位垫一张原图，直到粒子接手，所以调的人可以当场把真的视图藏起来。
     */
    static Item play(View anchor, Bitmap bmp, float sx, float sy, int mode, View follow, Runnable done) {
        return play(anchor, bmp, sx, sy, mode, follow, done, 1f, 1f);
    }

    /**
     * 从粒子拼回来。发消息、撤回后拼回来共用这一个入口，手感是同一套：从多大一圈飞进来（in.spread）、多快（in.speed）、开头不磨蹭（in.brisk）。
     * 头一版两处各用各的数，发消息是大范围快进、撤回拼回来是小范围慢进，看着不是一家的。
     */
    static Item playIn(View anchor, Bitmap bmp, float sx, float sy, View follow, Runnable done) {
        return play(anchor, bmp, sx, sy, IN, follow, done, Tune.f("in.speed", 1.3f), Tune.f("in.spread", 3.2f), Tune.f("in.brisk", 1f) > 0.5f);
    }

    /**
     * 粒子还在飞的时候，把这一块的图换成新拍的一张（大小要和原来一样，不一样就不换）。src 交进来就归这里管，用完回收。
     * 发消息用：新消息刚出现时里面的东西还没齐（字还没画、图还在加载、语音的时长还没出来），先拿当时的样子开演，
     * 边飞边换成最新的，等拼好的那一刻粒子的样子就是它真正的样子，交接时不跳。
     */
    static void refresh(final Item it, final Bitmap src) {
        if (src == null) return;
        if (it == null || !(it.home instanceof Stage) || src.getWidth() != it.srcW || src.getHeight() != it.srcH) {
            src.recycle();
            return;
        }
        final Stage s = (Stage) it.home;
        glHandler().post(() -> s.reload(it, src));
    }

    /** 同上，speed = 快慢的倍数（2 = 快一倍；粒子飞的路也跟着短一半）；spread = 飞多远的倍数（3 = 散开的范围大三倍）。 */
    static Item play(View anchor, Bitmap bmp, float sx, float sy, int mode, View follow, Runnable done, float speed, float spread) {
        return play(anchor, bmp, sx, sy, mode, follow, done, speed, spread, false);
    }

    /** 同上，brisk = 倒着放时开头不磨蹭（见 Item.brisk）。 */
    static Item play(View anchor, Bitmap bmp, float sx, float sy, int mode, View follow, Runnable done, float speed, float spread, boolean brisk) {
        if (!on() || bmp == null) return null;
        final Stage s = stage(anchor);
        if (s == null) return null;
        final int[] at = new int[2];
        s.decor.getLocationOnScreen(at);
        final Item it = item(bmp, sx - at[0], sy - at[1], s.density, 0);
        if (speed > 0.05f && speed != 1f) {
            it.sweep /= speed;
            it.life /= speed;
        }
        if (spread > 0.05f) it.spread = spread;
        it.brisk = brisk;
        it.reverse = mode == IN;
        it.done = done;
        if (mode == OUT) it.cover = it.bmp;
        if (follow != null) {
            final int[] f = new int[2];
            follow.getLocationOnScreen(f);
            it.follow = new WeakReference<>(follow);
            it.fdx = sx - f[0];
            it.fdy = sy - f[1];
        }
        s.add(it);
        return it;
    }
}
