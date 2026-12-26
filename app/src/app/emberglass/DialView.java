package app.emberglass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** A knurled lens ring seen from the side: drag it sideways to change a value, with a click at every step. */
final class DialView extends View {
    interface Turn { void to(float value); }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path(), index = new Path();
    private final float d;
    private Shader across, down;
    private float min, max = 100, step = 1, major = 10, value, drawn;
    private float downX, downValue;
    private boolean dragging;
    private String label = "";
    Turn turn;

    private static final float DEG = 2.5f, RAD = (float) Math.PI / 180;

    DialView(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        setFocusable(true);
        p.setFontFeatureSettings("tnum");
    }

    /** What the ring controls; the numbers are in the unit on screen. */
    void scale(String label, float min, float max, float step, float major) {
        if (label.equals(this.label) && min == this.min && max == this.max && step == this.step) return;
        this.label = label; this.min = min; this.max = max; this.step = step; this.major = major;
        drawn = value = Float.NaN;
    }

    void value(float v) {
        if (dragging || v == value) return;
        value = v;
        if (Float.isNaN(drawn) || !isShown()) drawn = v;
        setContentDescription(label + " " + number(v));
        invalidate();
    }

    private String number(float v) { return v == Math.rint(v) ? String.valueOf((int) v) : String.format(Thermal.locale(), "%.1f", v); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        across = new LinearGradient(0, 0, w, 0, new int[]{0xff15181a, 0xff24292c, 0xff454c51, 0xff596167, 0xff434a4f, 0xff23272a, 0xff141618},
                new float[]{0, .10f, .34f, .47f, .62f, .88f, 1}, Shader.TileMode.CLAMP);
        down = new LinearGradient(0, 0, 0, h, new int[]{0x33ffffff, 0x0affffff, 0x0d000000, 0x80000000, 0x1affffff, 0x1a000000, 0x8c000000},
                new float[]{0, .03f, .58f, .60f, .63f, .90f, 1}, Shader.TileMode.CLAMP);
        clip.rewind();
        clip.addRoundRect(0, 0, w, h, 14 * d, 14 * d, Path.Direction.CW);
        index.rewind();
        index.moveTo(w / 2f - 6 * d, 0); index.lineTo(w / 2f + 6 * d, 0); index.lineTo(w / 2f, 11 * d); index.close();
    }

    @Override protected void onDraw(Canvas cv) {
        if (Float.isNaN(value)) return;
        if (Math.abs(drawn - value) > step * 0.02f) { drawn += (value - drawn) * 0.4f; postInvalidateOnAnimation(); } else drawn = value;
        float w = getWidth(), h = getHeight(), cx = w / 2, r = w * 0.515f, band = Math.round(h * 0.60f);
        cv.save();
        cv.clipPath(clip);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xffffffff);
        p.setShader(across); cv.drawRect(0, 0, w, h, p);
        p.setShader(down); cv.drawRect(0, 0, w, h, p);
        p.setShader(null);
        float turned = drawn / step * DEG, pitch = 3.4f;
        for (float a = -78 - ((turned % pitch) + pitch) % pitch; a < 80; a += pitch) {   // knurling
            float q = (float) Math.cos(a * RAD), x = cx + r * (float) Math.sin(a * RAD), g = r * q * pitch * RAD;
            if (q < 0.12f) continue;
            p.setColor((int) (117 * q) << 24); cv.drawRect(x, band + 3 * d, x + g * 0.42f, h - 3 * d, p);
            p.setColor((int) (43 * q) << 24 | 0xffffff); cv.drawRect(x + g * 0.46f, band + 3 * d, x + g * 0.62f, h - 3 * d, p);
        }
        p.setTypeface(Look.strong);
        p.setTextSize(13 * d);
        p.setTextAlign(Paint.Align.CENTER);
        int every = Math.round(major / step);
        for (int i = (int) Math.ceil(min / step - 1e-3); i <= max / step + 1e-3; i++) {   // engraved scale
            float a = i * DEG - turned;
            if (Math.abs(a) > 74) continue;
            float q = (float) Math.cos(a * RAD), x = cx + r * (float) Math.sin(a * RAD);
            boolean big = i % every == 0;
            p.setColor((int) (255 * (big ? 0.95f : 0.5f) * Math.pow(q, 1.3)) << 24 | (Look.INK & 0xffffff));
            cv.drawRect(x - d / 2, 0, x + d / 2, (big ? 9 : 5) * d, p);
            if (!big || Math.abs(a) < 4.2f) continue;
            cv.save();
            cv.translate(x, 0);
            cv.scale(Math.max(0.3f, q), 1);
            cv.drawText(number(i * step), 0, 26 * d, p);
            cv.restore();
        }
        cv.restore();
        p.setColor(Look.INK);
        cv.drawPath(index, p);
        cv.drawRect(cx - 0.75f * d, 8 * d, cx + 0.75f * d, band - 4 * d, p);
        if (isFocused()) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); cv.drawRoundRect(d, d, w - d, h - d, 13 * d, 13 * d, p); }
    }

    private void set(float v) {
        v = Math.max(min, Math.min(max, Math.round(v / step) * step));
        if (v == value) return;
        value = v;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        setContentDescription(label + " " + number(v));
        if (turn != null) turn.to(v);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downValue = value; dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);   // the panel around it scrolls
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) set(downValue - (e.getX() - downX) / (getWidth() * 0.515f * DEG * RAD) * step);
                return true;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: dragging = false; return true;
            default: return true;
        }
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        int s = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0;
        if (s == 0) return super.onKeyDown(code, e);
        set(value + s * step);
        return true;
    }

    // a screen reader moves it like a slider
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
        super.onInitializeAccessibilityNodeInfo(n);
        n.setClassName("android.widget.SeekBar");
        n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) { set(value + step); return true; }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) { set(value - step); return true; }
        return super.performAccessibilityAction(action, args);
    }
}
