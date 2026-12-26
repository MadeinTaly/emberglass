package app.emberglass;

import android.graphics.Canvas;
import android.graphics.Paint;
import java.util.Locale;

/**
 * Draws markers, areas, labels and the scale bar over the thermal image, at any scale.
 * One instance per drawing thread (it owns its Paints): the on-screen view and the composite
 * renderer (web MJPEG, photos, video) each have their own.
 */
final class Overlay {
    private final Thermal th;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float k, ox, oy;   // image pixels -> canvas: x * k + ox
    private float u;           // size unit for lines and text: k without the zoom
    private float left, top, right, bottom;   // the part of the canvas the image covers
    /** Only markers and areas: the phone shows readings, scale and building verdict around the image. */
    volatile boolean bare;

    Overlay(Thermal th) { this.th = th; paint.setFontFeatureSettings("tnum"); }

    private float sz(float px) { return px * u / 3f; }   // sizes tuned for 3 canvas px per image px

    void draw(Canvas cv, float k, float ox, float oy) { draw(cv, k, ox, oy, 1); }

    /**
     * k = canvas pixels per displayed-image pixel, zoom included; (ox, oy) = where the image starts on the
     * canvas, negative when zoomed in: labels and the scale stay on the visible part, at their normal size.
     */
    void draw(Canvas cv, float k, float ox, float oy, float zoom) {
        paint.setTypeface(Look.strong);
        labels.clear();
        this.k = k;
        this.ox = ox;
        this.oy = oy;
        u = Math.max(1.5f, k / zoom);
        left = Math.max(0, ox);
        top = Math.max(0, oy);
        right = Math.min(cv.getWidth(), ox + th.outW() * k);
        bottom = Math.min(cv.getHeight(), oy + th.outH() * k);
        float[][] rs = th.regionStats;
        String[] w = th.words;
        boolean bar = th.scaleBar && !bare;
        if (bar) scaleBar(cv);
        float edge = right - (bar ? sz(110) : sz(8));
        if (th.markMax) mark(cv, th.maxI % Thermal.W, th.maxI / Thermal.W, 1, th.max, edge);
        if (th.markMin) mark(cv, th.minI % Thermal.W, th.minI / Thermal.W, -1, th.min, edge);
        if (th.markCenter) mark(cv, Thermal.W / 2, Thermal.H / 2, 0, th.center, edge);
        if (th.markSpot) mark(cv, th.spotX, th.spotY, 0, th.spot, edge);
        int n = 0;
        for (int[] r : th.regions) {
            if (n >= rs.length) break;
            float[] st = rs[n++];
            paint.setColor(Look.INK);
            paint.setStrokeWidth(sz(2));
            paint.setStyle(Paint.Style.STROKE);
            if (r[2] == 1 && r[3] == 1) {
                float[] c = th.toDisplay(r[0] + 0.5f, r[1] + 0.5f);
                float cx = ox + c[0] * k, cy = oy + c[1] * k;
                if (hidden(cx, cy, cx, cy)) continue;
                cv.drawCircle(cx, cy, sz(9), paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setTextSize(sz(22));
                pills(cv, bare ? brief(n, st) : th.areaLabel(n + "  " + th.fmt(st[1]), st), cx + sz(14), cy, cy, edge);
            } else {
                float[] a = th.toDisplay(r[0], r[1]), z = th.toDisplay(r[0] + r[2], r[1] + r[3]);
                float l = ox + Math.min(a[0], z[0]) * k, t = oy + Math.min(a[1], z[1]) * k;
                float rr = ox + Math.max(a[0], z[0]) * k, b = oy + Math.max(a[1], z[1]) * k;
                if (hidden(l, t, rr, b)) continue;
                cv.drawRect(l, t, rr, b, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setTextSize(sz(22));
                pills(cv, bare ? brief(n, st) : th.areaLabel(n + "  max " + th.fmt(st[1]) + "  " + w[6] + " " + th.fmt(st[2]), st), l + sz(2), t, b, edge);
            }
        }
        if (bare) return;
        String foot = (th.alarm ? (th.over ? w[0] + "  " : w[1] + " " + th.delta(th.rate) + "/min  ") : "")
                + "max " + th.fmt(th.max) + "  min " + th.fmt(th.min);
        paint.setTextSize(sz(26));
        pill(cv, foot, left + sz(10), bottom - sz(14), th.alarm ? Thermal.ALARM_COLOR : Look.INK, edge);
        if (th.buildingOn) {
            paint.setTextSize(sz(22));
            float y = top + sz(30);
            if (th.dewShare > 0) {
                pill(cv, String.format(Locale.US, "%s <= %s: %.1f%%", w[2], th.fmt(th.dewC), th.dewShare * 100), left + sz(10), y, Thermal.CONDENSATION_COLOR, edge);
                y += sz(32);
            }
            if (th.moldShare > 0) {
                pill(cv, String.format(Locale.US, "%s <= %s: %.1f%%", w[3], th.fmt(th.moldC), th.moldShare * 100), left + sz(10), y, Thermal.MOLD_COLOR, edge);
                y += sz(32);
            }
            if (th.watchShare > 0) {
                pill(cv, String.format(Locale.US, "%s <= %s: %.1f%%", w[4], th.fmt(th.watchC), th.watchShare * 100), left + sz(10), y, Thermal.WATCH_COLOR, edge);
                y += sz(32);
            }
            if (y == top + sz(30) && !Float.isNaN(th.dewMargin))
                pill(cv, w[5] + " " + th.delta(th.dewMargin), left + sz(10), y, Look.INK, edge);
        }
    }

    /** On the phone the panel has the rest. */
    private java.util.List<String> brief(int n, float[] st) { return java.util.Collections.singletonList(n + "  " + th.fmt(st[1])); }

    /** Nothing of it is on the visible part of a zoomed image. */
    private boolean hidden(float l, float t, float r, float b) { return r < left || l > right || b < top || t > bottom; }

    /** Lines of text above something, or below it when there is no room. */
    private void pills(Canvas cv, java.util.List<String> lines, float x, float above, float below, float edge) {
        float step = sz(32), rest = (lines.size() - 1) * step;
        float roof = top + (th.buildingOn && !bare ? sz(38) : 0);   // the building verdict is up there
        float y = above - roof > rest + sz(34) ? above - sz(8) - rest : Math.min(below + sz(28), bottom - sz(14) - rest);
        for (String l : lines) { pill(cv, l, x, y, Look.INK, edge); y += step; }
    }

    /** Text on a dark rounded backing, kept inside the image; readable over any palette color. */
    private void pill(Canvas cv, String text, float x, float baseline, int color, float edge) {
        float w = paint.measureText(text), pad = sz(6), asc = -paint.ascent(), desc = paint.descent();
        x = Math.max(left + pad, Math.min(x, edge - w - pad));
        baseline = Math.max(top + asc + pad, Math.min(baseline, bottom - desc - pad));
        bg.setColor(0xcc1e2123);
        cv.drawRoundRect(x - pad, baseline - asc - pad / 2, x + w + pad, baseline + desc + pad / 2, sz(6), sz(6), bg);
        paint.setColor(color);
        cv.drawText(text, x, baseline, paint);
    }

    /** Vertical color legend on the right edge, through the same contrast curve as the image. */
    private void scaleBar(Canvas cv) {
        int[] lut = th.lut();
        float x1 = right - sz(14), x0 = x1 - sz(16), y0 = top + sz(24), y1 = bottom - sz(54);
        float lo = th.viewLo, hi = th.viewHi, span = Math.max(hi - lo, 0.5f);
        paint.setStyle(Paint.Style.FILL);
        float step = Math.max(1, (y1 - y0) / 128f);
        for (float y = y0; y < y1; y += step) {
            float v = hi - (y - y0) / (y1 - y0) * span;
            int i = (int) th.index(v);
            paint.setColor(th.alarmOn && v >= th.alarmC ? Thermal.ALARM_COLOR : lut[i < 0 ? 0 : i > 255 ? 255 : i]);
            cv.drawRect(x0, y, x1, Math.min(y1, y + step + 1), paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, sz(1)));
        paint.setColor(Look.INK);
        cv.drawRect(x0, y0, x1, y1, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(sz(22));
        String a = th.fmt(hi), b = th.fmt(lo);
        pill(cv, a, x0 - sz(10) - paint.measureText(a), y0 + sz(16), Look.INK, x0 - sz(4));
        pill(cv, b, x0 - sz(10) - paint.measureText(b), y1, Look.INK, x0 - sz(4));
    }

    /** A ring with its reading; way 1 is the hottest point, -1 the coldest, 0 a chosen one. */
    private void mark(Canvas cv, int x, int y, int way, float c, float edge) {
        float[] at = th.toDisplay(x + 0.5f, y + 0.5f);
        float cx = ox + at[0] * k, cy = oy + at[1] * k;
        if (!hidden(cx, cy, cx, cy)) mark(cv, cx, cy, way, th.fmt(c), edge);
    }

    private void mark(Canvas cv, float cx, float cy, int way, String label, float edge) {
        float r = sz(way == 0 ? 20 : 10);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x99141618);   // dark edge first: the ring reads on white-hot and black-hot alike
        paint.setStrokeWidth(sz(6));
        cv.drawCircle(cx, cy, r, paint);
        if (way == 0) cv.drawCircle(cx, cy, sz(3), paint);
        paint.setColor(Look.INK);
        paint.setStrokeWidth(sz(3));
        cv.drawCircle(cx, cy, r, paint);
        paint.setStyle(Paint.Style.FILL);
        if (way == 0) cv.drawCircle(cx, cy, sz(3), paint);
        paint.setTextSize(sz(24));
        float sign = way == 0 ? 0 : sz(18), w = paint.measureText(label) + sign, pad = sz(8);
        float x = Math.max(left + pad, Math.min(cx - w / 2, edge - w - pad));
        float above = cy - r - sz(18), below = cy + r + sz(36);
        float y = above > top + sz(24) && !taken(x - pad, above - sz(24), x + w + pad, above + sz(9)) || taken(x - pad, below - sz(24), x + w + pad, below + sz(9)) ? above : below;
        labels.add(new android.graphics.RectF(x - pad, y - sz(24), x + w + pad, y + sz(9)));
        bg.setColor(0xcc1e2123);
        cv.drawRoundRect(x - pad, y - sz(24), x + w + pad, y + sz(9), sz(9), sz(9), bg);
        if (way != 0) {   // an arrow tells the hottest from the coldest without a color
            float ax = x + sz(6), ay = y - sz(8);
            arrow.rewind();
            arrow.moveTo(ax - sz(6), ay + way * sz(5)); arrow.lineTo(ax + sz(6), ay + way * sz(5)); arrow.lineTo(ax, ay - way * sz(5)); arrow.close();
            cv.drawPath(arrow, paint);
        }
        cv.drawText(label, x + sign, y, paint);
    }

    private final android.graphics.Path arrow = new android.graphics.Path();
    private final java.util.List<android.graphics.RectF> labels = new java.util.ArrayList<>();   // of this drawing, to keep them apart

    private boolean taken(float l, float t, float r, float b) {
        for (android.graphics.RectF f : labels) if (f.intersects(l, t, r, b)) return true;
        return false;
    }

    // --- relief: the same markers standing on the terrain ---

    private final float[] m = new float[16], turn = new float[9], at = new float[2];
    private float lo, span, amp, ratio;
    private int vw, vh;

    private void pose(Relief pose, int w, int h) {
        vw = w; vh = h;
        ratio = th.outW() / (float) th.outH();
        lo = th.viewLo;
        span = Math.max(th.viewHi - lo, 0.5f);
        amp = pose.amp * pose.tilt;
        pose.matrix(w / (float) Math.max(1, h), ratio, m, turn);
    }

    /** View position (in at) of a point of the displayed image, standing at temperature c. */
    private void stand(float dx, float dy, float c) {
        Relief.project(m, ratio, dx / th.outW(), dy / th.outH(), Math.max(-0.08f, Math.min(1.6f, (c - lo) / span)) * amp, vw, vh, at);
    }

    /** Temperature under a displayed-image point, as smooth as the terrain. */
    private float ground(float dx, float dy) {
        int[] s = th.toSensor(dx, dy);
        float sum = 0;
        for (int y = -1; y <= 1; y++)
            for (int x = -1; x <= 1; x++)
                sum += th.view[Math.max(0, Math.min(Thermal.H - 1, s[1] + y)) * Thermal.W + Math.max(0, Math.min(Thermal.W - 1, s[0] + x))];
        return sum / 9;
    }

    /** The displayed-image pixel whose terrain is nearest to a point of the view. */
    int[] pick(Relief pose, int w, int h, float px, float py) {
        pose(pose, w, h);
        int ow = th.outW(), oh = th.outH(), bx = 0, by = 0;
        float best = Float.MAX_VALUE;
        for (int y = 1; y < oh; y += 3)
            for (int x = 1; x < ow; x += 3) {
                stand(x, y, ground(x, y));
                float d = (at[0] - px) * (at[0] - px) + (at[1] - py) * (at[1] - py);
                if (d < best) { best = d; bx = x; by = y; }
            }
        return new int[]{bx, by};
    }

    void relief(Canvas cv, Relief pose, float glass, float density) {
        paint.setTypeface(Look.strong);
        labels.clear();
        u = density * 1.75f;
        left = top = 0;
        right = cv.getWidth();
        bottom = cv.getHeight();
        pose(pose, cv.getWidth(), cv.getHeight());
        int n = 0;
        float[][] rs = th.regionStats;
        for (int[] r : th.regions) {
            if (n >= rs.length) break;
            float[] a = th.toDisplay(r[0], r[1]), z = th.toDisplay(r[0] + r[2], r[1] + r[3]);
            float l = Math.min(a[0], z[0]), t = Math.min(a[1], z[1]), rr = Math.max(a[0], z[0]), b = Math.max(a[1], z[1]);
            arrow.rewind();
            for (int i = 0; i <= 48; i++) {   // the outline follows the ground
                float q = i % 12 / 12f, s = i / 12;
                float x = s == 0 ? l + (rr - l) * q : s == 1 ? rr : s == 2 ? rr - (rr - l) * q : l;
                float y = s == 0 ? t : s == 1 ? t + (b - t) * q : s == 2 ? b : s == 3 ? b - (b - t) * q : t;
                stand(x, y, ground(x, y));
                if (i == 0) arrow.moveTo(at[0], at[1]); else arrow.lineTo(at[0], at[1]);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(sz(3));
            paint.setColor(Look.INK);
            cv.drawPath(arrow, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(sz(24));
            stand((l + rr) / 2, t, rs[n][1]);
            String name = String.valueOf(++n);
            pill(cv, name, at[0] - paint.measureText(name) / 2, at[1] - sz(16), Look.INK, right);
        }
        if (th.markMin) stake(cv, th.minI % Thermal.W, th.minI / Thermal.W, -1, th.min);
        if (th.markSpot) stake(cv, th.spotX, th.spotY, 0, th.spot);
        if (th.markCenter) stake(cv, Thermal.W / 2, Thermal.H / 2, 0, th.center);
        if (th.markMax) stake(cv, th.maxI % Thermal.W, th.maxI / Thermal.W, 1, th.max);
        if (th.elecOn && !Float.isNaN(glass)) rise(cv, glass);
    }

    private void stake(Canvas cv, int x, int y, int way, float c) {
        float[] p = th.toDisplay(x + 0.5f, y + 0.5f);
        stand(p[0], p[1], c);
        mark(cv, at[0], at[1], way, th.fmt(c), right);
    }

    /** The rise of the worst area over its reference, as a dimension line from the glass to the peak. */
    private void rise(Canvas cv, float glass) {
        float[][] rs = th.regionStats;
        int[][] regions = th.regions.toArray(new int[0][]);   // the web page may remove one meanwhile
        int worst = -1;
        for (int i = 0; i < rs.length; i++) if (!Float.isNaN(rs[i][4]) && (worst < 0 || rs[i][4] > rs[worst][4])) worst = i;
        if (worst < 0 || worst >= regions.length || rs[worst][4] < 1) return;
        int[] r = regions[worst];
        int px = r[0], py = r[1];
        for (int y = r[1]; y < r[1] + r[3]; y++)
            for (int x = r[0]; x < r[0] + r[2]; x++) if (th.view[y * Thermal.W + x] > th.view[py * Thermal.W + px]) { px = x; py = y; }
        float[] p = th.toDisplay(px + 0.5f, py + 0.5f);
        stand(p[0], p[1], rs[worst][1]);
        float x1 = at[0], y1 = at[1];
        stand(p[0], p[1], glass);
        float x = Math.max(x1, at[0]) + sz(44), y2 = at[1], tip = sz(14);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(sz(3));
        paint.setColor(Look.INK);
        cv.drawLine(x - tip, y1, x, y1, paint);
        cv.drawLine(x, y1, x, y2, paint);
        cv.drawLine(x - tip, y2, x, y2, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(sz(32));
        pill(cv, "+" + th.delta(rs[worst][4]), x + sz(18), (y1 + y2) / 2 + sz(11), Look.INK, right);
    }
}
