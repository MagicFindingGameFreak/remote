package com.terrell.lgremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Laptop-style touchpad: drag moves the TV cursor, tap clicks, two-finger drag scrolls. */
public class TouchpadView extends View {
    private static final float SPEED = 1.6f;      // TV pointer units per finger pixel
    private static final float SCROLL_STEP = 40f; // finger pixels per scroll tick

    private TvClient tv;
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float tapSlop;
    private float lastX, lastY, accX, accY, accScroll, travel;
    private long downAt;
    private boolean multi;

    public TouchpadView(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        tapSlop = 12 * d;
        hint.setColor(0xFF6B7280);
        hint.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
        hint.setTextAlign(Paint.Align.CENTER);
    }

    public void setTv(TvClient tv) { this.tv = tv; }

    @Override protected void onDraw(Canvas c) {
        float y = getHeight() / 2f;
        c.drawText("Drag to move · Tap to click", getWidth() / 2f, y - 12, hint);
        c.drawText("Two fingers to scroll", getWidth() / 2f, y + 18, hint);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (tv == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX(); lastY = e.getY();
                downAt = e.getEventTime();
                travel = accX = accY = accScroll = 0;
                multi = false;
                getParent().requestDisallowInterceptTouchEvent(true); // keep the ScrollView from stealing drags
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
                multi = true;
                lastX = e.getX(0); lastY = e.getY(0); // finger count changed: re-anchor to avoid a jump
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX(0) - lastX, dy = e.getY(0) - lastY;
                lastX = e.getX(0); lastY = e.getY(0);
                travel += Math.abs(dx) + Math.abs(dy);
                if (e.getPointerCount() > 1) {
                    accScroll += dy;
                    int ticks = (int) (accScroll / SCROLL_STEP);
                    if (ticks != 0) {
                        accScroll -= ticks * SCROLL_STEP;
                        tv.input("type:scroll\ndx:0\ndy:" + ticks + "\n\n");
                    }
                } else if (!multi) {
                    accX += dx * SPEED; accY += dy * SPEED;
                    int ix = (int) accX, iy = (int) accY;
                    if (ix != 0 || iy != 0) {
                        accX -= ix; accY -= iy;
                        tv.input("type:move\ndx:" + ix + "\ndy:" + iy + "\ndown:0\n\n");
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!multi && travel < tapSlop && e.getEventTime() - downAt < 300) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    tv.input("type:click\n\n");
                    performClick();
                }
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override public boolean performClick() { return super.performClick(); }
}
