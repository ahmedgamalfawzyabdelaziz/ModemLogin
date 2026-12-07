package com.ahmed.modemlogin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.RectF;
import android.view.View;

/**
 * The connect screen: a router that draws its own signal. Three arcs sweep out one after another
 * while the modem is being reached, then settle when the page is ready. Nothing here touches the
 * network; it only reflects the state the app is already in.
 */
final class ConnectView extends View {

    static final int CONNECTING = 0;
    static final int CONNECTED = 1;
    static final int FAILED = 2;

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint led = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final Path body = new Path();
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int glowW, glowH, glowStage = -1;

    private int accent = 0xFF6A216E;
    private int dim = 0xFF6B6B72;
    private int bad = 0xFFC0322B;
    private int stage = CONNECTING;
    private boolean running;
    private long started;
    private long settled;

    ConnectView(Context c) {
        super(c);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        fill.setStyle(Paint.Style.FILL);
        led.setStyle(Paint.Style.FILL);
    }

    void setInk(int accent, int dim, int bad) {
        this.accent = accent;
        this.dim = dim;
        this.bad = bad;
        invalidate();
    }

    void setStage(int s) {
        if (stage == s) return;
        stage = s;
        if (s != CONNECTING) settled = System.currentTimeMillis();
        invalidate();
    }

    void start() {
        running = true;
        started = System.currentTimeMillis();
        stage = CONNECTING;
        invalidate();
    }

    void stop() {
        running = false;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        float cx = w / 2f;
        float bodyW = Math.min(w * 0.60f, 240 * d);
        float bodyH = bodyW * 0.40f;
        float cy = h * 0.56f;

        // how far the drawing has got: 0 while connecting, 1 when settled
        long now = System.currentTimeMillis();
        float t = running ? (now - started) / 1000f : 1f;
        float pulse = 0.5f + 0.5f * (float) Math.sin((now - started) / 420.0);
        if (stage != CONNECTING) pulse = 0.0f;

        // ---- three arcs above the router, each sweeping out in turn
        float baseY = cy - bodyH * 0.72f;
        for (int i = 0; i < 3; i++) {
            float r = bodyW * (0.30f + 0.22f * i);
            float stagger = 0.22f * i;
            float p = clamp((t - stagger) / 0.55f);
            if (stage == CONNECTED) p = 1f;
            if (stage == FAILED) p = 1f;
            if (p <= 0f) continue;
            int alpha;
            if (stage == CONNECTED) alpha = 235 - i * 45;
            else if (stage == FAILED) alpha = 60;
            else alpha = (int) (90 + 140 * p) - i * 25;
            if (alpha < 0) alpha = 0;
            stroke.setColor(withAlpha(accent, alpha));
            stroke.setStrokeWidth(Math.max(2f, 3.2f * d - i * 0.6f * d));
            arc.set(cx - r, baseY - r, cx + r, baseY + r);
            canvas.drawArc(arc, 200f, 140f * p, false, stroke);
            if (p < 1f) {
                // the leading dot of the arc still being drawn
                double a = Math.toRadians(200 + 140 * p);
                float dx = cx + (float) (r * Math.cos(a));
                float dy = baseY + (float) (r * Math.sin(a));
                fill.setColor(withAlpha(accent, 255));
                canvas.drawCircle(dx, dy, 2.6f * d, fill);
            }
        }

        // ---- a soft glow behind the router, so the screen is not just lines on white
        if (glowW != (int) w || glowH != (int) h || glowStage != stage) {
            glowW = (int) w;
            glowH = (int) h;
            glowStage = stage;
            int core = stage == FAILED ? 12 : 30;
            glow.setShader(new RadialGradient(cx, cy - bodyH * 0.30f, bodyW * 0.80f,
                    new int[] { withAlpha(accent, core), withAlpha(accent, 0) },
                    new float[] { 0f, 1f }, Shader.TileMode.CLAMP));
        }
        canvas.drawCircle(cx, cy - bodyH * 0.30f, bodyW * 0.80f, glow);

        // ---- the router body
        float left = cx - bodyW / 2f;
        float top = cy - bodyH / 2f;
        body.reset();
        body.addRoundRect(new RectF(left, top, left + bodyW, top + bodyH),
                bodyH * 0.34f, bodyH * 0.34f, Path.Direction.CW);
        fill.setColor(stage == FAILED ? withAlpha(dim, 120) : accent);
        canvas.drawPath(body, fill);

        // antennae
        stroke.setColor(withAlpha(accent, stage == FAILED ? 110 : 255));
        stroke.setStrokeWidth(3.4f * d);
        float ax = bodyW * 0.30f;
        float ay = bodyH * 0.10f;
        canvas.drawLine(cx - ax, top + ay, cx - ax - bodyW * 0.10f, top - bodyH * 0.62f, stroke);
        canvas.drawLine(cx + ax, top + ay, cx + ax + bodyW * 0.10f, top - bodyH * 0.62f, stroke);

        // three LEDs: the middle one breathes while connecting
        float ledY = cy + bodyH * 0.06f;
        for (int i = 0; i < 3; i++) {
            float lx = cx + (i - 1) * bodyW * 0.16f;
            int alpha;
            if (stage == FAILED) alpha = i == 1 ? 255 : 70;
            else if (stage == CONNECTED) alpha = 255;
            else alpha = (int) (120 + 135 * clamp(pulse - i * 0.15f));
            led.setColor(withAlpha(stage == FAILED ? (i == 1 ? bad : dim) : 0xFFFFFFFF, alpha));
            canvas.drawCircle(lx, ledY, 3.4f * d, led);
        }

        if (running) postInvalidateOnAnimation();
    }

    private static float clamp(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)), Color.red(color), Color.green(color), Color.blue(color));
    }
}
