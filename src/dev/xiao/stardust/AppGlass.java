package dev.xiao.stardust;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * “玻璃”页：亲手试一下模块在微信里用的那套融合玻璃。
 *
 * 两个 GlassBlob（一个最多四块，正好用的是在真机上编过的那支四块着色器）：
 *   上面  四颗水珠，都能拖。靠近就融成一片、拉开就断；融上、断开的那一下两块都会鼓一下再晃回来。
 *   下面  一条缩小版的输入栏：输入框、加号、发送、卡片。点加号，加号自己长成一张卡片；点输入框在“空 / 有字”之间切换，
 *         有字时加号缩回去、绿色的“发送”从它那儿长出来。和微信里那条输入栏是同一套弹簧。
 * 页面上的字放在底板里（玻璃后面），所以把水珠拖到字上能看到字被弯折。
 */
final class AppGlass {
    private AppGlass() {}

    private static final float[] K_DP = {4f, 8f, 16f};
    private static final String[] K_NAME = {"融合 弱", "融合 中", "融合 强"};
    private static final String[] MENU = {"相册", "拍摄", "位置", "文件"};
    private static final int PLUS = 0, FIELD = 1, SEND = 2, SHEET = 3;
    private static final float ROW_DP = 44f, SEND_DP = 36f, GAP_DP = 8f, SIDE_DP = 16f;
    private static final float SHEET_W_DP = 196f, SHEET_H_DP = 190f, SHEET_R_DP = 28f, SHEET_GAP_DP = 20f;
    private static final float BAR_AREA_DP = SIDE_DP + ROW_DP + SHEET_GAP_DP + SHEET_H_DP + 60f;

    static AppActivity.Page build(final AppActivity a) {
        final AppActivity.Page page = new AppActivity.Page();
        final int[] kChoice = {1};
        final boolean[] state = new boolean[2];           // 0：卡片开着；1：输入框里有字

        // ---- 底板里：字和几颗小键 ----
        final LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(24f), a.top() + Ui.dp(6f), Ui.dp(24f), 0);
        final TextView head = AppActivity.text(a, 30f, 0xFFFFFFFF, true);
        head.setText("是光，不是颜料");
        col.addView(head);
        final TextView sub = AppActivity.text(a, 13f, AppActivity.GOLD, false);
        sub.setText("真折射 · 色散 · 高光 · 连续曲率圆角");
        sub.setLetterSpacing(0.06f);
        col.addView(sub, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 8f));
        col.addView(AppActivity.body(a, "拖一拖这几颗水珠：靠近了像水滴一样融成一片，拉开又断开。"
                + "每一块都是着色器当场算出来的，透过它看到的背景真的被弯折了——拖到字上面看看。", AppActivity.INK2),
                AppActivity.lp(AppActivity.MATCH, AppActivity.WRAP, 14f));
        final LinearLayout chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        col.addView(chips, AppActivity.lp(AppActivity.WRAP, AppActivity.WRAP, 14f));
        page.content = col;

        // ---- 玻璃层 ----
        final FrameLayout glass = new FrameLayout(a);
        final float k = Ui.dpf(K_DP[kChoice[0]]);
        final int barBottom = a.insetBottom + Ui.dp(14f + 52f + 6f);        // 输入栏那一排坐在底栏上面

        final GlassBlob drops = new GlassBlob(a, a.scene());
        drops.snapMerge(k);
        for (int i = 0; i < 4; i++) {
            drops.add(0f, 0f, 1f, 1f, 0.5f);
            drops.draggable(i, true);
            drops.sheen(i, GlassSheen.GLASS);
        }
        drops.fill(3, AppActivity.ACCENT, GlassBlobMath.TINT_ALPHA);
        final Runnable home = () -> {
            final int w = drops.getWidth(), h = drops.getHeight();
            drops.place(0, w * 0.24f, h * 0.30f, Ui.dpf(64f), Ui.dpf(64f), Ui.dpf(32f));
            drops.place(1, w * 0.64f, h * 0.46f, Ui.dpf(136f), Ui.dpf(60f), Ui.dpf(30f));
            drops.place(2, w * 0.32f, h * 0.72f, Ui.dpf(88f), Ui.dpf(88f), Ui.dpf(44f));
            drops.place(3, w * 0.78f, h * 0.78f, Ui.dpf(50f), Ui.dpf(50f), Ui.dpf(25f));
        };
        drops.onLayout((b, w, h) -> {
            b.snap(0, w * 0.24f, h * 0.30f, Ui.dpf(64f), Ui.dpf(64f), Ui.dpf(32f));
            b.snap(1, w * 0.64f, h * 0.46f, Ui.dpf(136f), Ui.dpf(60f), Ui.dpf(30f));
            b.snap(2, w * 0.32f, h * 0.72f, Ui.dpf(88f), Ui.dpf(88f), Ui.dpf(44f));
            b.snap(3, w * 0.78f, h * 0.78f, Ui.dpf(50f), Ui.dpf(50f), Ui.dpf(25f));
        });
        final FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(AppActivity.MATCH, AppActivity.MATCH);
        dp.topMargin = a.top() + Ui.dp(120f);
        dp.bottomMargin = barBottom + Ui.dp(SIDE_DP + ROW_DP + 8f);
        glass.addView(drops, dp);

        final GlassBlob bar = new GlassBlob(a, a.scene());
        bar.snapMerge(k);
        for (int i = 0; i < 4; i++) bar.add(0f, 0f, 1f, 1f, 0.5f);
        final int field = GlassRecipeMath.barContainer(true);
        bar.fill(FIELD, field, 1f).fill(SHEET, field, 1f).fill(PLUS, field, 1f).fill(SEND, 0xFF07C160, GlassBlobMath.TINT_ALPHA);
        final Row row = new Row();
        bar.onLayout((b, w, h) -> {
            row.measure(w, h);
            b.snap(PLUS, row.plusX, row.cy, row.row, row.row, row.row / 2f);
            b.snap(FIELD, row.fieldX(state[1]), row.cy, row.fieldW(state[1]), row.row, row.row / 2f);
            if (state[1]) {
                b.snap(SEND, row.sendX, row.cy, row.sendW, row.send, row.send / 2f);
                b.hide(PLUS, row.plusX, row.cy);
            } else {
                b.snap(SEND, row.plusX, row.cy, 0f, 0f, 0f).hide(SEND, row.plusX, row.cy);
            }
            if (state[0]) b.snap(SHEET, row.sheetX, row.sheetY, row.sheetW, row.sheetH, row.sheetR);
            else b.snap(SHEET, row.plusX, row.cy, 0f, 0f, 0f).hide(SHEET, row.plusX, row.cy);
        });
        final Runnable closeMenu = () -> {
            if (!state[0]) return;
            state[0] = false;
            bar.hide(SHEET, row.plusX, row.cy);
        };
        final Runnable toggleText = () -> {
            state[1] = !state[1];
            bar.place(FIELD, row.fieldX(state[1]), row.cy, row.fieldW(state[1]), row.row, row.row / 2f);
            if (state[1]) {                 // 有字：加号缩回去，绿色的“发送”从它那儿长出来
                bar.hide(PLUS, row.plusX, row.cy);
                bar.show(SEND, row.plusX, row.cy).place(SEND, row.sendX, row.cy, row.sendW, row.send, row.send / 2f);
            } else {
                bar.hide(SEND, row.plusX, row.cy);
                bar.show(PLUS, row.plusX, row.cy).place(PLUS, row.plusX, row.cy, row.row, row.row, row.row / 2f);
            }
        };
        bar.onTap(PLUS, () -> {
            state[0] = !state[0];
            if (state[0]) bar.show(SHEET, row.plusX, row.cy).place(SHEET, row.sheetX, row.sheetY, row.sheetW, row.sheetH, row.sheetR);
            else bar.hide(SHEET, row.plusX, row.cy);
        });
        bar.quiet(FIELD, SHEET);
        bar.onTap(FIELD, () -> {
            closeMenu.run();
            toggleText.run();
        });
        bar.onTap(SEND, () -> {
            closeMenu.run();
            if (state[1]) toggleText.run();
        });
        bar.onTap(SHEET, closeMenu);
        bar.onMiss(closeMenu);
        drops.onMiss(closeMenu);
        bar.onContent(new Ink(row, state));
        final FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(AppActivity.MATCH, Ui.dp(BAR_AREA_DP), Gravity.BOTTOM);
        bp.bottomMargin = barBottom;
        glass.addView(bar, bp);
        page.glass = glass;

        // ---- 小键：融合的软硬、复位 ----
        final TextView[] ks = new TextView[K_DP.length];
        for (int i = 0; i < K_DP.length; i++) {
            final int choice = i;
            ks[i] = AppActivity.chip(a, K_NAME[i], () -> {
                kChoice[0] = choice;
                drops.merge(Ui.dpf(K_DP[choice]));
                bar.merge(Ui.dpf(K_DP[choice]));
                for (int j = 0; j < ks.length; j++) ks[j].setTextColor(j == choice ? AppActivity.GOLD : AppActivity.INK2);
            });
            final LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(AppActivity.WRAP, AppActivity.WRAP);
            p.rightMargin = Ui.dp(8f);
            chips.addView(ks[i], p);
        }
        for (int j = 0; j < ks.length; j++) ks[j].setTextColor(j == kChoice[0] ? AppActivity.GOLD : AppActivity.INK2);
        chips.addView(AppActivity.chip(a, "复位", home));
        return page;
    }

    /** 输入栏这一排的尺寸（像素），视图有了大小再量。 */
    private static final class Row {
        float w, cy, row, send, sendW, gap, side, plusX, sendX;
        float sheetX, sheetY, sheetW, sheetH, sheetR;

        void measure(int width, int height) {
            w = width;
            row = Ui.dpf(ROW_DP);
            send = Ui.dpf(SEND_DP);
            gap = Ui.dpf(GAP_DP);
            side = Ui.dpf(SIDE_DP);
            cy = height - side - row / 2f;
            plusX = w - side - row / 2f;                // 加号在右边，和微信一样
            sendW = Ui.dpf(58f);
            sendX = w - side - sendW / 2f;
            sheetW = Ui.dpf(SHEET_W_DP);
            sheetH = Ui.dpf(SHEET_H_DP);
            sheetR = Ui.dpf(SHEET_R_DP);
            sheetX = w - side - sheetW / 2f;
            sheetY = cy - row / 2f - Ui.dpf(SHEET_GAP_DP) - sheetH / 2f;
        }

        float fieldLeft() {
            return side;
        }

        float fieldRight(boolean text) {
            return text ? w - side - sendW - gap : w - side - row - gap;
        }

        float fieldX(boolean text) {
            return (fieldLeft() + fieldRight(text)) / 2f;
        }

        float fieldW(boolean text) {
            return Math.max(row, fieldRight(text) - fieldLeft());
        }
    }

    /** 玻璃上的字和图标：加号（卡片开着时转成 ×）、输入框里那行字、发送箭头、卡片里四项。 */
    private static final class Ink implements GlassBlob.Painter {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG), box = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Row row;
        private final boolean[] state;

        Ink(Row row, boolean[] state) {
            this.row = row;
            this.state = state;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeWidth(Ui.dpf(2f));
            text.setTypeface(Typeface.DEFAULT);
            text.setTextSize(Ui.dpf(16f));
        }

        @Override
        public void paint(Canvas c, GlassBlob b) {
            final float sheet = row.sheetH > 0f ? AppActivity.clamp01(b.baseHeight(SHEET) / row.sheetH) : 0f;
            final float sendK = AppActivity.clamp01(b.baseWidth(SEND) / Math.max(1f, row.sendW));

            // 加号：卡片开着时转成 ×
            if (b.visible(PLUS)) {
                c.save();
                c.translate(b.x(PLUS), b.y(PLUS));
                c.rotate(45f * sheet);
                final float arm = Ui.dpf(7f) * b.halfHeight(PLUS) / Math.max(1f, row.row / 2f);
                line.setColor(AppActivity.INK);
                c.drawLine(-arm, 0f, arm, 0f, line);
                c.drawLine(0f, -arm, 0f, arm, line);
                c.restore();
            }

            // 输入框里那行字（裁进输入框）
            if (b.visible(FIELD)) {
                final float l = b.x(FIELD) - b.halfWidth(FIELD), t = b.y(FIELD) - b.halfHeight(FIELD);
                final float r = b.x(FIELD) + b.halfWidth(FIELD), bt = b.y(FIELD) + b.halfHeight(FIELD);
                c.save();
                c.clipRect(l, t, r, bt);
                text.setColor(state[1] ? AppActivity.INK : AppActivity.INK3);
                c.drawText(state[1] ? "今晚的星星真好看" : "点这里，假装打了一行字", l + Ui.dpf(16f), b.y(FIELD) + text.getTextSize() * 0.35f, text);
                c.restore();
            }

            // “发送”两个字：跟着那颗绿键长出来
            if (b.visible(SEND) && sendK > 0.45f) {
                text.setTextAlign(Paint.Align.CENTER);
                text.setTextSize(Ui.dpf(14f));
                text.setColor(Ui.alpha(0xFFFFFFFF, AppActivity.clamp01((sendK - 0.45f) / 0.5f)));
                c.drawText("发送", b.x(SEND), b.y(SEND) + text.getTextSize() * 0.36f, text);
                text.setTextAlign(Paint.Align.LEFT);
                text.setTextSize(Ui.dpf(16f));
            }

            // 卡片里的四项：长到一半以后才淡入
            final float fade = AppActivity.clamp01((sheet - 0.5f) / 0.5f);
            if (b.visible(SHEET) && fade > 0f) {
                final float l = b.x(SHEET) - b.halfWidth(SHEET), t = b.y(SHEET) - b.halfHeight(SHEET);
                final float r = b.x(SHEET) + b.halfWidth(SHEET), bt = b.y(SHEET) + b.halfHeight(SHEET);
                final float cw = (r - l) / 2f, ch = (bt - t) / 2f, side = Ui.dpf(46f);
                c.save();
                c.clipRect(l, t, r, bt);
                text.setTextAlign(Paint.Align.CENTER);
                text.setTextSize(Ui.dpf(12f));
                for (int i = 0; i < MENU.length; i++) {
                    final float cx = l + cw * (i % 2 + 0.5f), cy = t + ch * (i / 2 + 0.5f) - Ui.dpf(8f);
                    box.setColor(Ui.alpha(0x33FFFFFF, fade));
                    c.drawRoundRect(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f, Ui.dpf(14f), Ui.dpf(14f), box);
                    text.setColor(Ui.alpha(AppActivity.INK2, fade));
                    c.drawText(MENU[i], cx, cy + side / 2f + Ui.dpf(17f), text);
                }
                text.setTextAlign(Paint.Align.LEFT);
                text.setTextSize(Ui.dpf(16f));
                c.restore();
            }
        }
    }
}
