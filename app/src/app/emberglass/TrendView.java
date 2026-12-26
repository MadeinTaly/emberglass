package app.emberglass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Line chart of the monitoring history: scene max and min, then the max of each area. The lines take the color of
 * their temperature; their names stand at the end of each line. Touch it to read a moment.
 */
final class TrendView extends View {
    private final Engine e;
    private final Thermal th;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private float touchX = Float.NaN;

    TrendView(Context c, Engine e) {
        super(c);
        this.e = e;
        th = e.th;
        d = getResources().getDisplayMetrics().density;
        p.setFontFeatureSettings("tnum");
        setContentDescription(c.getString(R.string.desc_trend));
    }

    private static int column(int k) { return k <= 2 ? k : 4 + (k - 2); }   // column of series k in a sample

    private String name(int k) {
        return k == 1 ? getContext().getString(R.string.lbl_max) : k == 2 ? getContext().getString(R.string.lbl_min) : getContext().getString(R.string.trend_area, k - 2);
    }

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        float left = 34 * d, right = w - 62 * d, top = 10 * d, bottom = h - 24 * d;
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Look.text);
        p.setTextSize(12 * d);
        p.setTextAlign(Paint.Align.LEFT);
        float[][] s = e.monitor.snapshot();
        if (s.length < 2) {
            p.setColor(Look.MUTED);
            p.setTextSize(14 * d);
            cv.drawText(getContext().getString(e.monitor.active() ? R.string.trend_collecting : R.string.trend_empty), 0, h / 2f, p);
            return;
        }
        int series = 2 + th.regionStats.length;
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (float[] r : s)
            for (int k = 1; k <= series; k++) {
                int col = column(k);
                if (col >= r.length || Float.isNaN(r[col])) continue;
                lo = Math.min(lo, r[col]); hi = Math.max(hi, r[col]);
            }
        boolean limit = th.alarmOn && th.alarmC < hi + (hi - lo) + 5;   // a threshold far above would flatten the lines
        if (limit) hi = Math.max(hi, th.alarmC);
        float pad = Math.max(0.5f, (hi - lo) * 0.06f);
        lo -= pad; hi += pad;
        float t0 = s[0][0], t1 = Math.max(t0 + 1e-3f, s[s.length - 1][0]), kx = (right - left) / (t1 - t0), ky = (bottom - top) / (hi - lo);

        // recessive grid with round values in the unit on screen
        float u0 = th.fahrenheit ? lo * 9 / 5 + 32 : lo, u1 = th.fahrenheit ? hi * 9 / 5 + 32 : hi, grid = 200;
        for (float g : new float[]{0.5f, 1, 2, 5, 10, 20, 50, 100}) if ((u1 - u0) / g <= 5) { grid = g; break; }
        for (int i = (int) Math.ceil(u0 / grid); i * grid <= u1; i++) {
            float y = bottom - (i * grid - u0) / (u1 - u0) * (bottom - top);
            p.setColor(Look.RAISED); cv.drawRect(left, y - d / 2, right, y + d / 2, p);
            p.setColor(Look.MUTED); cv.drawText(grid < 1 ? String.format(Thermal.locale(), "%.1f", i * grid) : String.valueOf(Math.round(i * grid)), 0, y + 4 * d, p);
        }
        SimpleDateFormat clock = new SimpleDateFormat(t1 - t0 < 600 ? "HH:mm:ss" : "HH:mm", Locale.US);
        p.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < 3; i++) {
            float t = t0 + (t1 - t0) * (i + 0.5f) / 3;
            cv.drawText(clock.format(new Date(e.monitor.startMs() + (long) (t * 1000))), left + (t - t0) * kx, h - 5 * d, p);
        }
        p.setTextAlign(Paint.Align.LEFT);
        if (limit) {
            float y = bottom - (th.alarmC - lo) * ky;
            p.setColor(Look.INK);
            cv.drawRect(left, y - 0.75f * d, right, y + 0.75f * d, p);
            p.setTypeface(Look.strong);
            cv.drawText(getContext().getString(R.string.set_threshold) + " " + th.fmt(th.alarmC), left, y - 6 * d, p);
        }

        p.setShader(new LinearGradient(0, bottom, 0, top, new int[]{0xffa24bc4, 0xffd4418f, 0xffee5a3c, 0xfff98b0a, 0xfffccc2a},
                new float[]{0, .3f, .55f, .78f, 1}, Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        float[] ends = new float[series + 1];
        for (int k = 1; k <= series; k++) {
            int col = column(k);
            p.setStrokeWidth((k == 1 ? 2.5f : 2) * d);
            Path path = new Path();
            ends[k] = Float.NaN;
            // up to 20000 samples on ~1000 pixels: one vertical stroke per pixel column, from its lowest to its
            // highest value, so no peak is lost
            boolean pen = false;
            for (int i = 0; i < s.length; ) {
                float v = col < s[i].length ? s[i][col] : Float.NaN;
                if (Float.isNaN(v)) { pen = false; i++; continue; }
                float x = left + (s[i][0] - t0) * kx, mn = v, mx = v, end = v;
                for (i++; i < s.length && (int) (left + (s[i][0] - t0) * kx) == (int) x && !Float.isNaN(s[i][col]); i++) {
                    end = s[i][col];
                    mn = Math.min(mn, end);
                    mx = Math.max(mx, end);
                }
                if (pen) path.lineTo(x, bottom - (v - lo) * ky); else path.moveTo(x, bottom - (v - lo) * ky);
                if (mx > mn) {
                    path.lineTo(x, bottom - (mn - lo) * ky);
                    path.lineTo(x, bottom - (mx - lo) * ky);
                    path.lineTo(x, bottom - (end - lo) * ky);
                }
                pen = true;
                ends[k] = bottom - (end - lo) * ky;
            }
            cv.drawPath(path, p);
        }
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);

        // names at the line ends, pushed apart where lines end close together
        Integer[] order = new Integer[series];
        for (int i = 0; i < series; i++) order[i] = i + 1;
        java.util.Arrays.sort(order, (a, b) -> Float.compare(Float.isNaN(ends[a]) ? 1e9f : ends[a], Float.isNaN(ends[b]) ? 1e9f : ends[b]));
        float free = top, room = 14 * d * series;
        p.setTypeface(Look.strong);
        for (int k : order) {
            room -= 14 * d;
            if (Float.isNaN(ends[k])) continue;
            p.setColor(Look.INK);
            cv.drawCircle(right, ends[k], 3.5f * d, p);
            float y = Math.min(Math.max(free, ends[k]), bottom - room);
            cv.drawText(name(k), right + 9 * d, y + 4 * d, p);
            free = y + 14 * d;
        }

        if (Float.isNaN(touchX)) return;
        float t = t0 + (Math.max(left, Math.min(right, touchX)) - left) / kx;
        int n = 0;
        while (n < s.length - 1 && Math.abs(s[n + 1][0] - t) <= Math.abs(s[n][0] - t)) n++;
        float x = left + (s[n][0] - t0) * kx;
        p.setColor(0x99f2f4f5);
        cv.drawRect(x - d / 2, top, x + d / 2, bottom, p);
        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add(clock.format(new Date(e.monitor.startMs() + (long) (s[n][0] * 1000))));
        for (int k = 1; k <= series; k++) if (column(k) < s[n].length && !Float.isNaN(s[n][column(k)])) lines.add(name(k) + "  " + th.fmt(s[n][column(k)]));
        float wide = 0;
        for (String l : lines) wide = Math.max(wide, p.measureText(l));
        float bx = x + 10 * d + wide + 16 * d > w ? x - 26 * d - wide : x + 10 * d;
        p.setColor(0xf2363b3f);
        cv.drawRoundRect(bx, top, bx + wide + 16 * d, top + (lines.size() * 17 + 10) * d, 8 * d, 8 * d, p);
        p.setColor(Look.INK);
        for (int i = 0; i < lines.size(); i++) cv.drawText(lines.get(i), bx + 8 * d, top + (i * 17 + 18) * d, p);
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int a = ev.getActionMasked();
        touchX = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL ? Float.NaN : ev.getX();
        invalidate();
        return true;
    }
}
