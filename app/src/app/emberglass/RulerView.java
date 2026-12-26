package app.emberglass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * The color scale as a temperature axis: palette, ticks and markers, plus a handle to drag for the threshold.
 * Horizontal under the image, vertical beside it in landscape.
 */
final class RulerView extends View {
    interface Drag { void to(float celsius); }

    private final Thermal th;
    private final boolean vertical;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tri = new Path();
    private final RectF box = new RectF();
    private final float d;
    /** Marked temperatures; the threshold handle, NaN for none. */
    float[] marks = {};
    float handle = Float.NaN;
    Drag drag;
    private String shown = "";

    RulerView(Context c, Thermal th, boolean vertical) {
        super(c);
        this.th = th;
        this.vertical = vertical;
        d = getResources().getDisplayMetrics().density;
        p.setFontFeatureSettings("tnum");
    }

    /** Redraws only when something visible changed; called at the refresh rate of the readings. */
    void update(float[] marks, float handle) {
        this.marks = marks;
        this.handle = handle;
        String now = th.num(th.viewLo) + th.num(th.viewHi) + java.util.Arrays.toString(marks) + handle + th.lut().hashCode() + th.viewEq
                + (th.buildingOn ? th.moldC + th.dewC : 0) + (th.alarmOn ? th.alarmC : 0);
        if (now.equals(shown)) return;
        shown = now;
        setFocusable(!Float.isNaN(handle));
        setContentDescription(getResources().getString(Float.isNaN(handle) ? R.string.desc_ruler : R.string.desc_ruler_threshold, th.fmt(Float.isNaN(handle) ? th.viewLo : handle), th.fmt(th.viewHi)));
        invalidate();
    }

    private float lo() { return th.viewLo; }
    private float hi() { return Math.max(th.viewHi, th.viewLo + 0.5f); }
    private float unit(float c) { return th.fahrenheit ? c * 9 / 5 + 32 : c; }
    private float celsius(float u) { return th.fahrenheit ? (u - 32) * 5 / 9 : u; }

    private float at(float c, float len) {
        float q = (c - lo()) / (hi() - lo());
        return vertical ? len * (1 - q) : len * q;
    }

    private void bar(Canvas cv, float from, float to, float thick) {
        if (vertical) cv.drawRect(0, from, thick, to, p); else cv.drawRect(from, 0, to, thick, p);
    }

    @Override protected void onDraw(Canvas cv) {
        float len = vertical ? getHeight() : getWidth(), b = 10 * d;
        int[] lut = th.lut();
        p.setStyle(Paint.Style.FILL);
        int steps = 160;
        for (int i = 0; i < steps; i++) {
            float t = lo() + (hi() - lo()) * (i + 0.5f) / steps;
            int k = Math.max(0, Math.min(255, (int) th.index(t)));
            p.setColor(th.buildingOn && t <= th.dewC ? Thermal.CONDENSATION_COLOR : th.buildingOn && t <= th.moldC ? Thermal.MOLD_COLOR : lut[k]);
            float a = len * i / steps, z = len * (i + 1) / steps + 1;
            if (vertical) bar(cv, len - z, len - a, b); else bar(cv, a, z, b);
        }
        // ticks at round values of the unit on screen, never closer than 7dp
        float u0 = unit(lo()), u1 = unit(hi()), perUnit = len / (u1 - u0), minor = 100, major = 500;
        for (float[] s : new float[][]{{0.1f, 0.5f}, {0.2f, 1}, {0.5f, 1}, {1, 5}, {2, 10}, {5, 20}, {10, 50}, {20, 100}, {50, 200}})
            if (s[0] * perUnit >= 7 * d && s[1] * perUnit >= 44 * d) { minor = s[0]; major = s[1]; break; }
        p.setTypeface(Look.text);
        p.setTextSize(12 * d);
        float hp = Float.isNaN(handle) ? Float.NaN : Math.max(27 * d, Math.min(len - 27 * d, at(handle, len)));
        for (int i = (int) Math.ceil(u0 / minor); i * minor <= u1; i++) {
            float v = i * minor, pos = at(celsius(v), len);
            boolean big = Math.abs(v / major - Math.round(v / major)) < 1e-3;
            p.setColor(big ? Look.MUTED : 0x70b4bbc0);
            float l = (big ? 9 : 5) * d;
            if (vertical) cv.drawRect(b + 4 * d, pos - d / 2, b + 4 * d + l, pos + d / 2, p);
            else cv.drawRect(pos - d / 2, b + 4 * d, pos + d / 2, b + 4 * d + l, p);
            if (!big || pos < 14 * d || pos > len - 14 * d || Math.abs(pos - hp) < 44 * d) continue;
            String t = major < 1 ? String.format(Thermal.locale(), "%.1f", v) : String.valueOf(Math.round(v));
            p.setTextAlign(vertical ? Paint.Align.LEFT : Paint.Align.CENTER);
            if (vertical) cv.drawText(t, b + 17 * d, pos + 4 * d, p); else cv.drawText(t, pos, b + 26 * d, p);
        }
        for (float m : marks) {
            if (Float.isNaN(m)) continue;
            float c = Math.max(8 * d, Math.min(len - 8 * d, at(m, len)));
            tri.rewind();
            if (vertical) { tri.moveTo(b - 3 * d, c); tri.lineTo(b + 6 * d, c - 5 * d); tri.lineTo(b + 6 * d, c + 5 * d); }
            else { tri.moveTo(c, b - 3 * d); tri.lineTo(c - 5 * d, b + 6 * d); tri.lineTo(c + 5 * d, b + 6 * d); }
            tri.close();
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(Look.BG); cv.drawPath(tri, p);
            p.setStyle(Paint.Style.FILL); p.setColor(Look.INK); cv.drawPath(tri, p);
        }
        if (Float.isNaN(hp)) return;
        p.setColor(Look.INK);
        if (vertical) { cv.drawRect(0, hp - d, b + 6 * d, hp + d, p); box.set(b + 4 * d, hp - 13 * d, getWidth(), hp + 13 * d); }
        else { cv.drawRect(hp - d, 0, hp + d, b + 8 * d, p); box.set(hp - 27 * d, b + 6 * d, hp + 27 * d, b + 32 * d); }
        cv.drawRoundRect(box, 8 * d, 8 * d, p);
        if (isFocused()) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); box.inset(3 * d, 3 * d); p.setColor(Look.BG); cv.drawRoundRect(box, 6 * d, 6 * d, p); p.setStyle(Paint.Style.FILL); }
        p.setColor(Look.BG);
        p.setTypeface(Look.strong);
        p.setTextSize(14 * d);
        p.setTextAlign(Paint.Align.CENTER);
        cv.drawText(th.num(handle), box.centerX(), box.centerY() + 5 * d, p);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (drag == null || Float.isNaN(handle)) return false;
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
            float q = vertical ? 1 - e.getY() / getHeight() : e.getX() / getWidth();
            move(lo() + Math.max(0, Math.min(1, q)) * (hi() - lo()));
        }
        return true;
    }

    private void move(float c) { drag.to(celsius(Math.round(unit(c) * 10) / 10f)); }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        int s = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0;
        if (s == 0 || drag == null || Float.isNaN(handle)) return super.onKeyDown(code, e);
        move(handle + s * 0.5f);
        return true;
    }
}
