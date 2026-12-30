package com.ahmed.modemlogin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.provider.Settings;
import android.view.View;

/**
 * Wavy progress indicator in the app's own teal/navy identity.
 *
 * Determinate mode fills from the RTL start edge (right) with a sine wave whose
 * phase advances only while visible; indeterminate mode moves a wavy segment.
 * The percentage/status text always lives beside it in the UI, never inside it.
 * Animation stops when detached/hidden and when the system animator duration
 * scale is zero (reduced motion), leaving a static wave.
 */
final class WavyProgressView extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private float fraction = -1f; // -1 = indeterminate
    private float phase;
    private boolean running;

    WavyProgressView(Context context, int trackColor, int fillColor) {
        super(context);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeCap(Paint.Cap.ROUND);
        track.setColor(trackColor);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeCap(Paint.Cap.ROUND);
        fill.setColor(fillColor);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }


    void setPercent(int percent) {
        fraction = percent < 0 ? -1f : WavyProgressMath.clampFraction(percent / 100f);
        updateRunning();
        invalidate();
    }

    void setIndeterminate() {
        fraction = -1f;
        updateRunning();
        invalidate();
    }

    int percentForTest() {
        return fraction < 0 ? -1 : Math.round(fraction * 100f);
    }

    private boolean reducedMotion() {
        try {
            return Settings.Global.getFloat(getContext().getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Exception e) {
            return false;
        }
    }

    private void updateRunning() {
        running = getVisibility() == View.VISIBLE && isAttachedToWindow() && !reducedMotion();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateRunning();
    }

    @Override protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateRunning();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Math.round(18 * getResources().getDisplayMetrics().density);
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), height);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        if (width <= 0 || height <= 0) return;
        float stroke = Math.max(3f, height * 0.28f);
        float amplitude = Math.max(1f, (height - stroke) / 2f);
        float wavelength = Math.max(28f, height * 2.4f);
        float midY = height / 2f;
        track.setStrokeWidth(stroke);
        fill.setStrokeWidth(stroke);
        // Track: quiet straight line behind the wave.
        canvas.drawLine(stroke / 2f, midY, width - stroke / 2f, midY, track);
        float startX;
        float endX;
        if (fraction >= 0) {
            // RTL: progress grows from the right (start) edge.
            endX = width - stroke / 2f;
            startX = endX - (width - stroke) * fraction;
            if (fraction == 0f) {
                canvas.drawCircle(endX, midY, stroke / 2f, fill);
            } else {
                drawWave(canvas, startX, endX, midY, wavelength, amplitude);
            }
        } else {
            float segment = width * 0.38f;
            float travel = width + segment;
            float offset = ((phase * 90f) % travel);
            endX = width - offset + segment / 2f;
            startX = endX - segment;
            drawWave(canvas, Math.max(stroke / 2f, startX),
                    Math.min(width - stroke / 2f, endX), midY, wavelength, amplitude);
        }
        if (running) {
            phase += 0.12f;
            postInvalidateDelayed(32);
        }
    }

    private void drawWave(Canvas canvas, float startX, float endX, float midY,
                          float wavelength, float amplitude) {
        if (endX <= startX) return;
        path.reset();
        float step = Math.max(2f, wavelength / 16f);
        for (float x = startX; x <= endX; x += step) {
            float y = midY + WavyProgressMath.waveY(x, wavelength, amplitude, phase);
            if (x == startX) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.lineTo(endX, midY + WavyProgressMath.waveY(endX, wavelength, amplitude, phase));
        canvas.drawPath(path, fill);
    }
}
