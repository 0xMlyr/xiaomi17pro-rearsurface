package top.mlyr.rearsurface.service.servicepage;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.RoundedCorner;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import top.mlyr.rearsurface.presentation.ServicePage;

/**
 * 背屏 cutout / 圆角标定画布。
 *
 * 业务保留：当前主要 servicepage 尚无切换机制，本页暂不可达（未 register）。
 * 需要标定时通过 ServicePageManager.register + switchTo("debug") 接入。
 */
public class ScreenViewDebug extends ServicePage {

    public ScreenViewDebug() { super("debug"); }

    @Override
    public View createView(Context ctx, Display display) {
        Rect bounds = new Rect();
        Display.Mode mode = display.getMode();
        bounds.set(0, 0, mode.getPhysicalWidth(), mode.getPhysicalHeight());
        int w = bounds.width();
        int h = bounds.height();

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(0xFFFFFFFF);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        DisplayCutout cutout = display.getCutout();
        if (cutout != null) {
            for (Rect r : cutout.getBoundingRects()) {
                View hole = new View(ctx);
                hole.setBackground(createStrokeDrawable(0, 0xFFFF0000, 5));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        r.width(), r.height());
                lp.leftMargin = r.left;
                lp.topMargin = r.top;
                root.addView(hole, lp);
            }
        }

        addCornerOutline(ctx, root,
                display.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT),
                display.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT),
                display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT),
                display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT),
                w, h);

        TextView txt = new TextView(ctx);
        txt.setText(w + "x" + h + "\ncutout left");
        txt.setTextColor(0x80FFFFFF);
        txt.setTextSize(20);
        txt.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER;
        root.addView(txt, tlp);

        int leftInset = cutout != null ? cutout.getSafeInsetLeft() : 0;
        RoundedCorner tr = display.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT);
        RoundedCorner br = display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT);
        int cornerSafeTop = tr != null ? tr.getCenter().y : 0;
        int cornerSafeBot = br != null ? br.getCenter().y : h;

        int margin = dpToPx(ctx, 4);
        int safeLeft = leftInset + margin;
        int safeTop = cornerSafeTop + margin;
        int safeRight = w - margin;
        int safeBottom = cornerSafeBot - margin;

        View safeRect = new View(ctx);
        safeRect.setBackground(createStrokeDrawable(0x2200FF00, 0xFF00FF00, 5));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                safeRight - safeLeft, safeBottom - safeTop);
        slp.leftMargin = safeLeft;
        slp.topMargin = safeTop;
        root.addView(safeRect, slp);

        return root;
    }

    @Override
    public void onDetach() {}

    private static Drawable createStrokeDrawable(int fillColor, int strokeColor, int strokeWidth) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(strokeWidth, strokeColor);
        return d;
    }

    private static void addCornerOutline(Context ctx, FrameLayout root,
            RoundedCorner tl, RoundedCorner tr, RoundedCorner br, RoundedCorner bl,
            int displayW, int displayH) {
        RoundedCorner[] corners = {tl, tr, br, bl};
        float density = ctx.getResources().getDisplayMetrics().density;
        int strokeW = (int) (5 * density);
        for (RoundedCorner rc : corners) {
            if (rc == null) continue;
            int r = rc.getRadius();
            if (r <= 0) continue;
            android.graphics.Point c = rc.getCenter();
            if (c == null) continue;

            View arc = new View(ctx) {
                @Override
                protected void onDraw(Canvas canvas) {
                    Paint p = new Paint();
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(strokeW);
                    p.setColor(0xFFFF0000);
                    p.setAntiAlias(true);
                    p.setPathEffect(new DashPathEffect(
                            new float[]{10 * density, 10 * density}, 0));

                    Path path = new Path();
                    int px = r, py = r;
                    float startAngle = 0;
                    switch (rc.getPosition()) {
                        case RoundedCorner.POSITION_TOP_LEFT: startAngle = 180; break;
                        case RoundedCorner.POSITION_TOP_RIGHT: startAngle = 270; break;
                        case RoundedCorner.POSITION_BOTTOM_RIGHT: startAngle = 0; break;
                        case RoundedCorner.POSITION_BOTTOM_LEFT: startAngle = 90; break;
                    }
                    RectF oval = new RectF(px - r, py - r, px + r, py + r);
                    path.arcTo(oval, startAngle, 90);
                    canvas.drawPath(path, p);
                }
            };
            FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(r * 2, r * 2);
            alp.leftMargin = c.x - r;
            alp.topMargin = c.y - r;
            root.addView(arc, alp);
        }
    }

    private static int dpToPx(Context ctx, int dp) {
        return (int) (dp * ctx.getResources().getDisplayMetrics().density);
    }
}
