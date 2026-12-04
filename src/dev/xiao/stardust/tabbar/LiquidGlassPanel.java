package dev.xiao.stardust.tabbar;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;

import dev.xiao.stardust.TabGlass;

/**
 * The bar's glass pill.
 *
 * <p>Only the shell is left of the original view (WeChat-LiquidGlass 0.2.3,
 * which reproduced KernelSU's effect stack by hand): where it sits, how it is
 * measured and what the installer and the drag controller call on it. The
 * drawing itself is done by this module's glass engine — the Java port of
 * Kyant0/AndroidLiquidGlass — through {@link TabGlass.Pill}, so the bar is the
 * same material as the chat input bar and the popups.
 */
final class LiquidGlassPanel extends View {

    /** The engine's effect chain is AGSL throughout; below this there is no glass panel. */
    static final int MIN_SDK = 33;

    private final TabGlass.Pill mPill;

    LiquidGlassPanel(Context ctx, ViewGroup backdrop, float density, boolean night) {
        super(ctx);
        mPill = new TabGlass.Pill(this, backdrop, night);
        setWillNotDraw(false);
    }

    /** Press progress and the droplet's centre, in this view's coordinates. */
    void setInteraction(float progress, float centreX) {
        mPill.interaction(progress, centreX);
    }

    void setTheme(boolean night) {
        mPill.theme(night);
    }

    /**
     * Contributes nothing to a WRAP_CONTENT parent.
     *
     * <p>The host sizes itself to the tab bar. A plain View measured MATCH_PARENT
     * against an AT_MOST spec would report the full parent height and stretch the
     * host to the whole screen; FrameLayout re-measures MATCH_PARENT children
     * with an EXACTLY spec afterwards, which is when the real size arrives.
     */
    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(
                MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY
                        ? MeasureSpec.getSize(widthSpec) : 0,
                MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY
                        ? MeasureSpec.getSize(heightSpec) : 0);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        mPill.size(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        mPill.draw(canvas);
    }
}
