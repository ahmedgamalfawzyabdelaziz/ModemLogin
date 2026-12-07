package com.ahmed.modemlogin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * The one control on the page: a small gear drawn with the framework canvas, no drawable and no
 * library. Ring, eight teeth and a hub, sized to whatever the layout gives it.
 */
final class GearView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    GearView(Context ctx) {
        super(ctx);
        density = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(1.7f * density);
    }

    void setInk(int color) {
        paint.setColor(color);
        invalidate();
    }

    private float dp(float v) { return v * density; }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float outer = Math.min(w, h) / 2f - dp(4f);
        float ring = outer - dp(3.4f);
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * 2 * i / 8 - Math.PI / 2;
            float x0 = cx + (float) (Math.cos(a) * (ring - dp(2.2f)));
            float y0 = cy + (float) (Math.sin(a) * (ring - dp(2.2f)));
            float x1 = cx + (float) (Math.cos(a) * (outer + dp(1.6f)));
            float y1 = cy + (float) (Math.sin(a) * (outer + dp(1.6f)));
            c.drawLine(x0, y0, x1, y1, paint);
        }
        c.drawCircle(cx, cy, ring, paint);
        c.drawCircle(cx, cy, ring * 0.34f, paint);
    }
}
