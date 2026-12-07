package com.ahmed.modemlogin;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The pull-down strip: a handle at the top edge, a card that slides down with the connection state
 * and the last speed reading, and hides itself again. It reads what the app already knows; it never
 * opens a connection of its own. The refresh button is a user action and is the only thing that can
 * start a measurement from here.
 */
final class StatusStrip extends FrameLayout {

    private final LinearLayout panel;
    private final TextView line1;
    private final TextView line2;
    private final View handle;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float d;
    private final int panelH;
    private boolean open;
    private float downY;
    private Runnable onRefresh;

    private final Runnable autoHide = new Runnable() {
        public void run() { hide(); }
    };

    StatusStrip(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        panelH = Math.round(96 * d);
        setClipChildren(false);

        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF16161A);
        float r = 18 * d;
        bg.setCornerRadii(new float[] { 0, 0, 0, 0, r, r, r, r });
        panel.setBackground(bg);
        panel.setPadding(Math.round(18 * d), Math.round(12 * d), Math.round(18 * d), Math.round(12 * d));

        line1 = new TextView(c);
        line1.setTextSize(15);
        line1.setTextColor(Color.WHITE);
        line1.setSingleLine(true);
        panel.addView(line1);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Math.round(6 * d), 0, 0);
        line2 = new TextView(c);
        line2.setTextSize(13);
        line2.setTextColor(0xFFB9B7C0);
        row.addView(line2, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView refresh = new TextView(c);
        refresh.setText(R.string.strip_refresh);
        refresh.setTextSize(13);
        refresh.setTextColor(0xFFE9C7EC);
        refresh.setPadding(Math.round(10 * d), Math.round(4 * d), Math.round(10 * d), Math.round(4 * d));
        refresh.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (onRefresh != null) onRefresh.run();
                handler.removeCallbacks(autoHide);
                handler.postDelayed(autoHide, 8000);
            }
        });
        row.addView(refresh);
        panel.addView(row);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, panelH,
                Gravity.TOP);
        panel.setTranslationY(-panelH);
        addView(panel, plp);

        handle = new View(c);
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0x4D6A216E);
        hb.setCornerRadius(3 * d);
        handle.setBackground(hb);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(Math.round(52 * d), Math.round(6 * d),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hlp.topMargin = Math.round(8 * d);
        addView(handle, hlp);
        handle.setOnTouchListener(new OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = e.getRawY();
                        handler.removeCallbacks(autoHide);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dy = Math.max(0, Math.min(panelH, e.getRawY() - downY));
                        panel.setTranslationY(-panelH + dy);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dy = Math.max(0, Math.min(panelH, e.getRawY() - downY));
                        if (dy > panelH * 0.35f) show();
                        else hide();
                        return true;
                    }
                }
                return false;
            }
        });
    }

    void setOnRefresh(Runnable r) { onRefresh = r; }

    void setLines(String a, String b) {
        line1.setText(a);
        line2.setText(b);
    }

    boolean isOpen() { return open; }

    void show() {
        open = true;
        handler.removeCallbacks(autoHide);
        panel.animate().translationY(0f).setDuration(180).start();
        handle.animate().alpha(0f).setDuration(120).start();
        handler.postDelayed(autoHide, 6000);
    }

    void hide() {
        if (!open) {
            panel.setTranslationY(-panelH);
            handle.setAlpha(1f);
            return;
        }
        open = false;
        handler.removeCallbacks(autoHide);
        panel.animate().translationY(-panelH).setDuration(180).start();
        handle.animate().alpha(1f).setDuration(160).start();
    }
}
