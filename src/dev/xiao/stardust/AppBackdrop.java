package dev.xiao.stardust;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * 星尘应用的背景：深色的夜空，几团慢慢游走的彩色光、一片会眨的星星、几行大字和几道细光环，再斜着铺一层很淡的署名水印。
 * 全用代码画，没有图片。它放在底板（GlassScene）里，是所有玻璃“后面的那一层”——玻璃折射、色散的就是它，
 * 所以特意放了大字和细线：有清楚的边，才看得出光被弯了。
 * 只在页面开着的时候动（AppActivity 在 onResume / onPause 里开关）。
 */
final class AppBackdrop extends View {
    static final String MARK = "MichaelXZY6";

    private static final int[] ORBS = {0xFF7B5CFF, 0xFF22D3EE, 0xFFFF4FA3, 0xFFFFB347, 0xFF34D399};
    private static final String[] WORDS = {"LIQUID GLASS", "星尘 STARDUST", "折射 · 色散 · 融合", "REFRACTION", "是光，不是颜料"};
    private static final int STARS = 150;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), orb = new Paint(Paint.ANTI_ALIAS_FLAG), star = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint word = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG), mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader[] glow = new Shader[ORBS.length];
    private final float[] sx = new float[STARS], sy = new float[STARS], sr = new float[STARS], sp = new float[STARS];
    private final long born = SystemClock.uptimeMillis();
    private boolean running = true;
    /** 光团的亮度（开场时从 0 慢慢亮起来）。 */
    private float energy = 1f;
    /** 背景大字的浓淡（上面压着要读的字时调淡）。calm 每帧朝 calmTo 靠一点。 */
    private float calm = 1f, calmTo = 1f;

    AppBackdrop(Context c) {
        super(c);
        final Random r = new Random(20261205L);
        for (int i = 0; i < STARS; i++) {
            sx[i] = r.nextFloat();
            sy[i] = r.nextFloat();
            sr[i] = 0.4f + r.nextFloat() * 1.1f;
            sp[i] = r.nextFloat() * 6.283f;
        }
        for (int i = 0; i < ORBS.length; i++) {
            final int col = ORBS[i];
            glow[i] = new RadialGradient(0f, 0f, 1f, new int[]{Ui.alpha(col, 0.85f), Ui.alpha(col, 0.32f), col & 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        }
        word.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        word.setLetterSpacing(0.04f);
        ring.setStyle(Paint.Style.STROKE);
        mark.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mark.setLetterSpacing(0.18f);
        star.setColor(0xFFFFFFFF);
    }

    void run(boolean on) {
        if (running == on) return;
        running = on;
        if (on) invalidate();
    }

    void words(float v) {
        calmTo = Math.max(0f, Math.min(1f, v));
        invalidate();
    }

    void energy(float v) {
        energy = Math.max(0f, Math.min(1f, v));
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        fill.setShader(new LinearGradient(0f, 0f, 0f, h, new int[]{0xFF0B0B1E, 0xFF07080F, 0xFF030308}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        final int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        final float t = (SystemClock.uptimeMillis() - born) / 1000f;
        final float d = Ui.density;
        c.drawRect(0f, 0f, w, h, fill);

        // 彩色光团：各走各的慢圈
        for (int i = 0; i < ORBS.length; i++) {
            final float px = w * (0.5f + 0.42f * (float) Math.sin(t * (0.11f + 0.023f * i) + i * 1.7f));
            final float py = h * (0.5f + 0.40f * (float) Math.cos(t * (0.083f + 0.019f * i) + i * 2.3f));
            final float rad = w * (0.46f + 0.10f * (float) Math.sin(t * 0.21f + i));
            orb.setShader(glow[i]);
            orb.setAlpha(Math.round(255f * energy * (0.62f + 0.16f * (float) Math.sin(t * 0.3f + i * 0.9f))));
            c.save();
            c.translate(px, py);
            c.scale(rad, rad);
            c.drawCircle(0f, 0f, 1f, orb);
            c.restore();
        }

        // 星星
        for (int i = 0; i < STARS; i++) {
            final float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * (0.6f + (i % 7) * 0.13f) + sp[i]));
            star.setAlpha(Math.round(200f * tw));
            c.drawCircle(sx[i] * w, sy[i] * h, sr[i] * d, star);
        }

        // 大字：一行向左、一行向右慢慢漂
        calm += (calmTo - calm) * 0.06f;
        word.setTextSize(44f * d);
        for (int i = 0; i < WORDS.length; i++) {
            final float y = h * (0.20f + 0.155f * i);
            final float tw = word.measureText(WORDS[i]) + 80f * d;
            final float dir = (i & 1) == 0 ? -1f : 1f;
            float x = ((t * (9f + 2.5f * i) * d * dir) % tw + tw) % tw - tw;
            word.setColor(Ui.alpha(i == 1 ? 0xFFFFD27A : 0xFFFFFFFF, (0.085f + 0.02f * (i % 3)) * calm));
            for (; x < w; x += tw) c.drawText(WORDS[i], x, y, word);
        }

        // 细光环：慢慢转的几段弧
        ring.setStrokeWidth(1.5f * d);
        for (int i = 0; i < 3; i++) {
            final float cx = w * (i == 1 ? 0.78f : 0.24f), cy = h * (0.30f + 0.24f * i), rr = (70f + 46f * i) * d;
            ring.setColor(Ui.alpha(ORBS[(i + 1) % ORBS.length], 0.55f * energy));
            c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, (t * (14f + 5f * i)) % 360f, 250f, false, ring);
            ring.setColor(Ui.alpha(0xFFFFFFFF, 0.20f * energy));
            c.drawArc(cx - rr * 0.72f, cy - rr * 0.72f, cx + rr * 0.72f, cy + rr * 0.72f, 360f - (t * (9f + 4f * i)) % 360f, 140f, false, ring);
        }

        // 署名水印：斜着铺满，很淡
        mark.setTextSize(13f * d);
        mark.setColor(0x0EFFFFFF);
        c.save();
        c.rotate(-24f, w / 2f, h / 2f);
        final float stepX = mark.measureText(MARK) + 64f * d, stepY = 92f * d;
        int row = 0;
        for (float y = -h * 0.3f; y < h * 1.3f; y += stepY, row++) {
            for (float x = -w * 0.5f + (row & 1) * stepX * 0.5f; x < w * 1.5f; x += stepX) c.drawText(MARK, x, y, mark);
        }
        c.restore();

        if (running) postInvalidateOnAnimation();
    }
}
