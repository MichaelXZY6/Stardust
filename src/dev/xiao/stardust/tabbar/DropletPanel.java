package dev.xiao.stardust.tabbar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;

import dev.xiao.stardust.TabGlass;

/**
 * The selection droplet — Kyant's {@code LiquidBottomTabs} selection block:
 *
 * <pre>
 * drawBackdrop(
 *     backdrop = combinedBackdrop,          // page + a scaled copy of the tabs
 *     effects = { lens(refractionHeight = 10.dp * progress,
 *                      refractionAmount = 14.dp * progress,
 *                      depthEffect = true, chromaticAberration = true) },
 *     highlight = { pillHighlight.copy(alpha = progress) },
 *     onDrawSurface = { drawRect(black @ 0.1f, alpha = 1 - progress)
 *                       drawRect(black @ 0.03f * progress) })
 * .innerShadow { InnerShadow(radius = 8.dp * progress, black @ 0.15f, alpha = progress) }
 * </pre>
 *
 * <p>The glass itself is drawn by this module's engine (the Java port of
 * Kyant0/AndroidLiquidGlass) through {@link TabGlass.Drop}. What stays here is
 * the part that knows WeChat: the copy of the tab row the droplet looks at —
 * each tab enlarged about its own centre and shown in the selected colour,
 * with badges left in their own colour — and how wide the refracting rim may
 * be before it eats into a tab's icon.
 *
 * <p>That scaled copy is what makes the icon under the droplet appear enlarged
 * and bent while dragging, and it is why the droplet sits above the real tabs
 * rather than below them.
 */
final class DropletPanel extends View implements TabGlass.Copy {

    /** Kyant: refractionHeight = 10.dp * progress, on a 56dp-tall droplet. */
    private static final float REFRACTION_DP = 10f;
    /** Kyant: refractionAmount = 14.dp * progress, on a 56dp-tall droplet. */
    private static final float AMOUNT_DP = 14f;
    /** Slightly wider than the previous ~15% rim, without reaching the centre. */
    private static final float REFRACTION_FRACTION = 0.18f;
    /**
     * Kyant: the tinted copy's content scales {@code lerp(1f, 1.2f, progress)}.
     *
     * <p>Halved here. Kyant's droplet is 56dp tall around a ~42dp icon-plus-
     * label stack; WeChat's bar is a third shorter (46dp of droplet) while its
     * tabs are just as big, so there is far less room to grow into and a full
     * 1.2× pushes the icon straight through the rim.
     */
    private static final float TAB_ZOOM = 0.1f;

    private WeakReference<ViewGroup> mTabRowRef;
    private final float mDensity;
    private final TabGlass.Drop mDrop;

    /** The glass pill: the droplet looks through to it, as Kyant's does to the tinted copy's glass. */
    void setPill(View pill) {
        mDrop.pill(pill);
    }

    private static final android.graphics.PorterDuffXfermode SRC_ATOP =
            new android.graphics.PorterDuffXfermode(
                    android.graphics.PorterDuff.Mode.SRC_ATOP);
    private final Paint mAccent = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int mAccentCache;

    /**
     * WeChat's selected-tab colour, read off whichever tab is currently selected
     * so it follows the app's own theme rather than being hard-coded.
     */
    private int accentColour(ViewGroup tabRow) {
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (!tab.isSelected()) {
                continue;
            }
            int c = firstLabelColour(tab, 0);
            // Reject near-white / near-black: before the selection settles this
            // reads an *unselected* label, and caching that turned the whole
            // tinted copy white. Never cache — the theme can flip at runtime.
            if (c != 0 && !isNeutral(c)) {
                mAccentCache = c;
                return c;
            }
        }
        return mAccentCache != 0 ? mAccentCache : 0xFF07C160; // WeChat green
    }

    private static boolean isNeutral(int c) {
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        return max - min < 24;
    }

    private int firstLabelColour(View v, int depth) {
        if (depth > 4 || v.getVisibility() != VISIBLE) {
            return 0;
        }
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            if (tv.getBackground() == null && tv.getText() != null
                    && tv.getText().length() > 0) {
                return tv.getCurrentTextColor() | 0xFF000000;
            }
            return 0;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                int c = firstLabelColour(g.getChildAt(i), depth + 1);
                if (c != 0) {
                    return c;
                }
            }
        }
        return 0;
    }

    /**
     * Draws one tab with KernelSU's {@code LocalContentColor} applied.
     *
     * <p>The tint has to be a single layer over the tab's own {@code draw()}.
     * Walking down to leaf views and tinting those instead looks equivalent but
     * silently drops anything a <em>container</em> paints for itself — no group
     * ever gets drawn, only its children — and that is exactly where WeChat
     * keeps the unread bubble, which is why it vanished from the droplet.
     *
     * <p>Whatever carries its own colour is then repainted on top, untinted, so
     * the bubble stays red instead of going green with the rest of the tab.
     */
    private void drawTab(Canvas c, View tab, int accent) {
        if (tab.getVisibility() != VISIBLE
                || tab.getWidth() <= 0 || tab.getHeight() <= 0) {
            return;
        }
        if (tab.isSelected()) {
            // The selected tab is already painted in the accent colour by the
            // app itself, so the tint has nothing to add — and QQ's selected
            // glyph is not one flat colour but a blue disc with a white mark
            // cut into it, which a flat SRC_ATOP pass would collapse into a
            // silhouette. Drawn as-is it keeps that detail, and its badge with
            // it. The tint is for the tabs the droplet is sliding *towards*.
            tab.draw(c);
            return;
        }
        int w = tab.getWidth();
        int h = tab.getHeight();
        // The bubble hangs off the icon's top-right and can reach past the tab's
        // own bounds, so the layer is grown rather than clipped to them.
        float pad = h * 0.5f;
        int l = c.saveLayer(-pad, -pad, w + pad, h + pad, null);
        tab.draw(c);
        mAccent.setColor(accent);
        mAccent.setXfermode(SRC_ATOP);
        c.drawRect(-pad, -pad, w + pad, h + pad, mAccent);
        mAccent.setXfermode(null);
        c.restoreToCount(l);
        // Repaint the badges untinted. Drawing the badge view itself renders
        // nothing — WeChat keeps the TextView for layout and paints the bubble
        // from its parent — so the tab is redrawn as a whole, clipped to the
        // badge's own capsule. Whoever actually paints those pixels, the
        // untinted copy is what survives inside the clip.
        //
        // What counts as a badge is "does this view draw at all", asked through
        // willNotDraw(). Asking whether it has a background instead missed QQ's
        // QUIBadge, which paints its bubble in onDraw and carries no background
        // — so the red dot fell through to the tint and came out accent blue.
        if (tab instanceof ViewGroup) {
            mBadgeCount = 0;
            collectBadges((ViewGroup) tab, 0f, 0f, 0);
            if (mBadgeCount > 0) {
                int s = c.save();
                mBadgeClip.reset();
                for (int i = 0; i < mBadgeCount; i++) {
                    android.graphics.RectF r = mBadges.get(i);
                    float rr = r.height() * 0.5f;
                    mBadgeClip.addRoundRect(r, rr, rr, Path.Direction.CW);
                }
                c.clipPath(mBadgeClip);
                tab.draw(c);
                c.restoreToCount(s);
            }
        }
    }

    /**
     * True for views that own their colour and must survive the accent tint.
     *
     * <p>KernelSU's content colour reaches the icon and the label; everything
     * else in the tab — the unread bubble, the little dot — is styled in its own
     * right and would read as a green blob if it were tinted along with them.
     */
    private static boolean ownsItsColour(View v) {
        HostApp app = LiquidGlassModule.app();
        if (app != null && app.isTabIconClass(v.getClass().getName())) {
            return false;
        }
        return !(v instanceof android.widget.TextView && v.getBackground() == null);
    }

    /** Badge bounds, kept as a pool: this runs on every frame of a drag. */
    private final java.util.ArrayList<android.graphics.RectF> mBadges =
            new java.util.ArrayList<>(4);
    private int mBadgeCount;
    private final Path mBadgeClip = new Path();

    private void addBadge(float l, float t, float r, float b) {
        if (mBadgeCount == mBadges.size()) {
            mBadges.add(new android.graphics.RectF());
        }
        mBadges.get(mBadgeCount++).set(l, t, r, b);
    }

    /** Collects the bounds of everything in the tab that owns its colour. */
    private void collectBadges(ViewGroup parent, float ox, float oy, int depth) {
        if (depth > 4) {
            return;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != VISIBLE
                    || child.getWidth() <= 0 || child.getHeight() <= 0) {
                continue;
            }
            // QQ's icon-only layout centres QUIBadge with translationY rather
            // than relaying it out. The untinted repaint has to clip where the
            // badge is actually drawn; using left/top alone leaves the lower
            // half outside the clip, where the accent pass turns it blue.
            float cx = ox + child.getLeft() + child.getTranslationX();
            float cy = oy + child.getTop() + child.getTranslationY();
            if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) {
                collectBadges((ViewGroup) child, cx, cy, depth + 1);
            } else if (ownsItsColour(child) && !child.willNotDraw()) {
                addBadge(cx, cy, cx + child.getWidth(), cy + child.getHeight());
            }
        }
    }

    /**
     * Half-height of a tab's content stack, measured from the tab's centre.
     *
     * <p>WeChat wraps the icon and the label in one container, so its bounds
     * are what has to clear the lens.
     */
    private static float contentHalfHeight(ViewGroup tabRow) {
        if (tabRow == null || tabRow.getChildCount() == 0) {
            return 0f;
        }
        View tab = TabBarBridge.tabAt(tabRow, 0);
        if (tab == null || tab.getHeight() <= 0) {
            return 0f;
        }
        float centre = tab.getHeight() * 0.5f;
        if (!(tab instanceof ViewGroup) || ((ViewGroup) tab).getChildCount() == 0) {
            return centre;
        }
        View content = ((ViewGroup) tab).getChildAt(0);
        // QQ's Material TabView exposes a full-column RelativeLayout here, not
        // the tight icon+label stack WeChat exposes. Treating 0..tabHeight as
        // content leaves no room for a rim and clamps the lens to almost zero.
        if (content.getVisibility() != VISIBLE || content.getHeight() <= 0
                || (content.getTop() <= 1
                && content.getBottom() >= tab.getHeight() - 1)) {
            return -1f;
        }
        return Math.max(centre - content.getTop(),
                content.getTop() + content.getHeight() - centre);
    }

    private float mProgress;

    DropletPanel(Context ctx, ViewGroup pager, ViewGroup tabRow,
                 float density, boolean night) {
        super(ctx);
        mTabRowRef = new WeakReference<>(tabRow);
        mDensity = density;
        mDrop = new TabGlass.Drop(this, pager, tabRow, this, night);
        setWillNotDraw(false);
    }

    void setTheme(boolean night) {
        mDrop.theme(night);
    }

    /** Rebinds the tab row when the host app rebuilds its dynamic bottom bar. */
    void setTabRow(ViewGroup tabRow) {
        mTabRowRef = new WeakReference<>(tabRow);
        mDrop.tabRow(tabRow);
    }

    /** Press progress, 0..1, driven by the drag controller's spring. */
    void setProgress(float p) {
        if (mProgress != p) {
            mProgress = p;
            syncLens();
        }
    }

    /**
     * The droplet slides and stretches through view properties, which move it on
     * the render thread without redrawing it; what it looks at has to be taken
     * again from where it now is.
     */
    void refresh() {
        mDrop.moved();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        mDrop.size(w, h);
        syncLens();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        mDrop.draw(canvas);
    }

    /**
     * How wide the refracting rim may be.
     *
     * <p>Kyant's 10dp band sits just outside its tab content. WeChat's is the
     * same size inside a shorter droplet, so a fixed 10dp swallows the top of
     * the icon while the label — whose glyphs sit well inside their box — stays
     * clear, and the droplet reads as lopsided. Take the band from the room the
     * content actually leaves instead, never more than Kyant asks for.
     */
    private void syncLens() {
        int h = getHeight();
        float p = mProgress;
        float band = REFRACTION_DP * mDensity;
        if (h > 0) {
            float half = contentHalfHeight(mTabRowRef.get());
            if (half > 0f) {
                float scale = ViewGeom.cumulativeScale(this);
                float contentSafe = Math.max(0f,
                        h * 0.5f - half * (1f + TAB_ZOOM * p) / scale);
                // Let a small part of the wider rim overlap the content bounds.
                float preferred = Math.min(band, h * REFRACTION_FRACTION);
                band = Math.min(band, Math.max(contentSafe, preferred));
            }
        }
        mDrop.press(p, band, band * (AMOUNT_DP / REFRACTION_DP));
    }

    /**
     * The tab row as the droplet sees it: Kyant's tinted copy. The canvas is in
     * the row's own coordinates.
     */
    @Override
    public void paint(Canvas c, float p) {
        ViewGroup tabRow = mTabRowRef.get();
        if (tabRow == null) {
            return;
        }
        // Each tab scales about its OWN centre, exactly as Kyant does
        // (graphicsLayer on each tab Column). Scaling the whole row about one
        // point instead shoves distant tabs outward and blows the nearby one up.
        float scale = 1f + TAB_ZOOM * p;
        int accent = accentColour(tabRow);
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View tab = tabRow.getChildAt(i);
            if (tab.getVisibility() != VISIBLE) {
                continue;
            }
            int ts = c.save();
            c.scale(scale, scale,
                    tab.getLeft() + tab.getWidth() * 0.5f,
                    tab.getTop() + tab.getHeight() * 0.5f);
            c.translate(tab.getLeft(), tab.getTop());
            // The whole layer is rendered in the accent colour, so whichever tab
            // the droplet passes over shows as selected immediately, without
            // waiting for the selection to actually change on release.
            drawTab(c, tab, accent);
            c.restoreToCount(ts);
        }
    }
}
