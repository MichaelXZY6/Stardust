package dev.xiao.stardust;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.opengl.GLES30;

import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * 不上屏的检查：在手机后台开一块离屏画布，把粒子消散画几帧存成图（不碰屏幕、不碰微信）。
 *   adb shell 'CLASSPATH=$(pm path dev.xiao.stardust | cut -d: -f2) app_process / dev.xiao.stardust.DustCheck /data/local/tmp/dust'
 * 出来的是 dust-0.png … 各是特效走到不同时刻的样子，最后一张是“飞回来”走到一半。
 */
public final class DustCheck {
    public static void main(String[] args) throws Exception {
        final String out = args.length > 0 ? args[0] : "/data/local/tmp/dust";
        final float density = 4f;
        final int W = 1440, H = 720;
        // 一条像聊天气泡的东西：绿底圆角 + 几行字
        final Bitmap src = Bitmap.createBitmap(900, 260, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(src);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF2BA245);
        c.drawRoundRect(0, 0, 900, 260, 40, 40, p);
        // 不能画字（这种后台进程里没有字体），画几道深色的条和点当“字”
        p.setColor(0xFF111111);
        for (int row = 0; row < 2; row++) {
            for (int i = 0; i < 9; i++) c.drawRoundRect(48 + i * 88, 70 + row * 90, 48 + i * 88 + (i % 3 == 0 ? 30 : 64), 110 + row * 90, 8, 8, p);
        }

        final Dust.Egl egl = new Dust.Egl();
        if (!egl.open(null, W, H)) {
            System.out.println("dust: no EGL");
            return;
        }
        final Dust.Gl g = new Dust.Gl();
        if (!g.init()) {
            System.out.println("dust: shader failed");
            return;
        }
        final Dust.Item it = Dust.item(src, 120, 360, density, 0);
        it.backAt = 3f;
        g.upload(it);
        System.out.println("dust: ok, cell=" + it.cell + " particles=" + it.cols * it.rows + " sweep=" + it.sweep + " total=" + it.total());
        final float[] es = {0f, 0.25f, 0.5f, 0.8f, 1.2f, 3f + it.backDur() * 0.5f};
        final long t0 = System.nanoTime();
        for (int i = 0; i < es.length; i++) {
            final float t = it.timeAt(es[i]);
            g.begin(W, H);
            if (t >= 0f) g.draw(it, t, density);
            GLES30.glFinish();
            final ByteBuffer buf = ByteBuffer.allocateDirect(W * H * 4);
            GLES30.glReadPixels(0, 0, W, H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf);
            final Bitmap raw = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            raw.copyPixelsFromBuffer(buf);
            // 读回来是上下颠倒的；垫一层深灰（聊天页的底色）再存
            final Bitmap img = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            final Canvas ic = new Canvas(img);
            ic.drawColor(0xFF111111);
            ic.scale(1f, -1f, W / 2f, H / 2f);
            ic.drawBitmap(raw, 0f, 0f, null);
            try (FileOutputStream o = new FileOutputStream(out + "-" + i + ".png")) {
                img.compress(Bitmap.CompressFormat.PNG, 100, o);
            }
        }
        System.out.println("dust: " + es.length + " frames in " + (System.nanoTime() - t0) / 1000000 + " ms -> " + out + "-N.png");
        egl.close();
    }
}
