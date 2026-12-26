package app.emberglass;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Locale;

/**
 * Turns 256x384 frames (top: ISP image, bottom: uint16 kelvin*64 per pixel) into temperatures,
 * statistics, a rendered bitmap and a JPEG for the web stream.
 */
final class Thermal {
    static final int W = 256, H = 192;
    /** Render scale, adapted to the phone: 4x when it keeps up, down to 2x on slow phones. */
    static volatile int SCALE = 4;
    private float renderMs = 0;
    static final String[] PALETTES = {"iron", "rainbow", "white", "black", "lava", "arctic", "medical", "redhot"};
    static final int MAX_REGIONS = 6;

    // settings (written by UI / web, read by the frame thread)
    volatile int palette = 0;
    volatile int denoise = 1;          // 0 off .. 3 strong temporal smoothing
    /**
     * Image rotation in quarter turns clockwise, remembered separately for each phone orientation
     * (index = Surface.ROTATION_*): the camera is fixed to the phone, so each way of holding it needs its own.
     */
    final int[] rotFor = {0, 3, 2, 1};
    volatile int displayRot = 0;
    volatile boolean mirror = false;   // for a camera facing the user

    int quarter() { return rotFor[displayRot & 3] & 3; }
    int outW() { return quarter() % 2 == 0 ? W : H; }
    int outH() { return quarter() % 2 == 0 ? H : W; }

    /** Sensor coordinates (continuous, 0..W x 0..H) to displayed-image coordinates. */
    float[] toDisplay(float x, float y) {
        if (mirror) x = W - x;
        switch (quarter()) {
            case 1: return new float[]{H - y, x};
            case 2: return new float[]{W - x, H - y};
            case 3: return new float[]{y, W - x};
            default: return new float[]{x, y};
        }
    }

    /** Displayed-image coordinates to sensor coordinates, continuous and unclamped (for texture corners). */
    float[] toSensorF(float dx, float dy) {
        float x, y;
        switch (quarter()) {
            case 1: x = dy; y = H - dx; break;
            case 2: x = W - dx; y = H - dy; break;
            case 3: x = W - dy; y = dx; break;
            default: x = dx; y = dy;
        }
        if (mirror) x = W - x;
        return new float[]{x, y};
    }

    /** Displayed-image pixel to sensor pixel (inverse of toDisplay), clamped to the sensor. */
    int[] toSensor(float dx, float dy) { return toSensor(dx, dy, quarter(), mirror); }

    /** As toSensor, for a given rotation and mirror (snapshot them once to map a whole image consistently). */
    static int[] toSensor(float dx, float dy, int quarter, boolean mirror) {
        float x, y;
        switch (quarter & 3) {
            case 1: x = dy; y = H - dx; break;
            case 2: x = W - dx; y = H - dy; break;
            case 3: x = W - dy; y = dx; break;
            default: x = dx; y = dy;
        }
        if (mirror) x = W - x;
        return new int[]{Math.max(0, Math.min(W - 1, (int) x)), Math.max(0, Math.min(H - 1, (int) y))};
    }
    volatile int spotX = W / 2, spotY = H / 2;
    private volatile int flatFieldLeft = 0;
    volatile boolean markMax = true, markMin = true, markCenter = false, markSpot = true, scaleBar = true;
    volatile boolean fahrenheit = false;
    volatile boolean alarmOn = false;   // isotherm: pixels at or above alarmC are painted in the alarm color
    volatile float alarmC = 60;
    volatile boolean rangeLock = false; // fixed color scale instead of automatic
    /** Contrast: plateau histogram equalization (detail everywhere) or linear min..max (proportional). */
    volatile boolean equalize = true;
    private static final int BINS = 512;
    private final int[] hist = new int[BINS];
    private final float[] eqMap = new float[BINS];   // palette index per bin, smoothed over time
    private boolean eqReady;   // processing thread only
    /** Set by resetStream() (any thread); the processing thread then restarts range, curve and denoise. */
    private volatile boolean streamReset;
    volatile float rangeLo = 15, rangeHi = 40;

    // building diagnostics: indoor air, its humidity, outdoor air
    volatile boolean buildingOn = false;
    volatile float airC = 20, rh = 50, outC = 0;
    static final int CONDENSATION_COLOR = 0xff3d8bff, MOLD_COLOR = 0xfff06abb, WATCH_COLOR = 0xff39c7a0;
    volatile float dewC, moldC, watchC, fRsiMin = Float.NaN, fRsiReq = Float.NaN;
    /** Share of the image (0..1) at or below the dew point, the mold limit and the 70% limit. */
    volatile float dewShare, moldShare, watchShare;
    /** Surface RH at the coldest point and at the spot, and coldest point minus dew point; NaN until a frame is analysed. */
    volatile float coldRh = Float.NaN, dewMargin = Float.NaN, spotRh = Float.NaN;
    volatile boolean envelopeValid;

    // electrical inspection: rise of each area over area 1 (similar component) or over ambient air
    volatile boolean elecOn = false, elecVsAmbient = false;
    volatile float loadPct = 100;   // load of the component while measured, for the full-load estimate

    // rate-of-rise alarm on the scene max, C per minute (0 = off)
    volatile float rateAlarm = 0;
    volatile float rate;
    volatile boolean rateHigh;
    private final long[] rateT = new long[61];   // nanoTime: a float of seconds loses precision after days of uptime
    private final float[] rateV = new float[61];
    private int rateN, rateHead;
    private long rateLastNs;
    static final int ALARM_COLOR = 0xffd5e51b;

    /** Measurement regions in image pixels {x, y, w, h}; a 1x1 region is a point. */
    final java.util.List<int[]> regions = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Per region {min, max, avg, fRsi, dT, severity, surface RH at min, dT at full load}, same order as regions. */
    volatile float[][] regionStats = new float[0][];

    void addRegion(int x, int y, int w, int h) {
        x = Math.max(0, Math.min(W - 1, x));
        y = Math.max(0, Math.min(H - 1, y));
        w = Math.max(1, Math.min(W - x, w));
        h = Math.max(1, Math.min(H - y, h));
        if (regions.size() >= MAX_REGIONS) regions.remove(0);
        regions.add(new int[]{x, y, w, h});
    }

    // Rendering (bitmap + JPEG) is the costly part: only while someone looks (screen, stream, photo).
    private volatile long renderUntil = Long.MAX_VALUE;

    void want() { renderUntil = System.nanoTime() + 3_000_000_000L; }

    /** JPEG encoding is only for the web stream and snapshots: asked for separately. */
    private volatile long jpegUntil;
    void wantJpeg() { want(); jpegUntil = System.nanoTime() + 3_000_000_000L; }

    // --- frame hand-off: the USB thread only copies; one processing thread takes the newest frame ---
    private final ByteBuffer pending = ByteBuffer.allocateDirect(W * H * 2 * 2).order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer work = ByteBuffer.allocateDirect(W * H * 2 * 2).order(ByteOrder.LITTLE_ENDIAN);
    private boolean hasPending;
    private Thread worker;
    /** When the last frame arrived (nanoTime), 0 before the first. */
    long lastFrameNs() { return camLastNs; }

    /** Hold: new camera frames are ignored and the held one can still be measured, recolored and saved. */
    volatile boolean frozen;
    volatile float camFps;   // frames arriving from the camera
    private volatile long camLastNs;

    /** Called by the USB reader (or the replay) for every frame; never blocks on processing. */
    void submit(ByteBuffer frame) {
        long now = System.nanoTime();
        if (camLastNs != 0) camFps = camFps * 0.9f + 0.1f * 1e9f / (now - camLastNs);
        camLastNs = now;
        frame.rewind();
        if (frame.remaining() > pending.capacity()) return;   // not a frame of the negotiated size
        synchronized (pending) {
            pending.clear();
            pending.put(frame);
            hasPending = true;   // an older unprocessed frame is simply replaced
            pending.notify();
            if (worker == null && !workerStopped) {
                worker = new Thread(this::work, "thermal");
                worker.setDaemon(true);
                worker.start();
            }
        }
    }

    private boolean workerStopped;   // guarded by pending

    /** Ends the processing thread for good (Engine.shutdown): it would otherwise wait forever and leak its buffers. */
    void stop() {
        synchronized (pending) {
            workerStopped = true;
            if (worker != null) worker.interrupt();
            worker = null;
        }
    }

    private void work() {
        while (true) {
            synchronized (pending) {
                while (!hasPending) {
                    try { pending.wait(); } catch (InterruptedException e) { return; }
                }
                work.clear();
                pending.flip();
                work.put(pending);
                hasPending = false;
            }
            work.flip();
            try { onFrame(work); } catch (Throwable e) { android.util.Log.e("emberglass", "frame", e); }   // never let processing die
        }
    }

    /**
     * Renders a new frame and waits for it; null if no frame arrives in time (camera unplugged or stalled),
     * so photos, videos and snapshots fail instead of silently reusing an old picture.
     */
    Bitmap freshBitmap(long timeoutMs) {
        want();
        Bitmap old = bitmap;
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (frameLock) {
            while (bitmap == old && System.currentTimeMillis() < end) {
                try { frameLock.wait(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        Bitmap b = bitmap;
        return b != old ? b : null;
    }

    // outputs
    final short[] raw = new short[W * H];   // last raw frame in sensor orientation, for /raw
    volatile boolean warming = true;
    volatile float min, max, center, spot;
    volatile int minI, maxI;
    volatile float fps;
    volatile boolean alarm;   // max over alarmC while that alarm is on, or rising too fast
    volatile boolean over;    // the first of the two
    volatile Runnable onAlarm;   // called on the processing thread when an alarm starts
    volatile Bitmap bitmap;
    volatile byte[] jpeg;
    final Object frameLock = new Object();
    long frames;

    private final float[] t = new float[W * H];
    private final float[] ff = new float[W * H];
    private final double[] ffSum = new double[W * H];
    private final int[] px = new int[W * H];
    private float lo = Float.NaN, hi;   // processing thread only; resetStream() asks via streamReset
    private long lastNs;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // flat-field requests are applied by the processing thread, which owns ffSum and ff
    private volatile int ffRequest;   // 1 = start, 2 = clear

    void startFlatField() {
        frozen = false;   // it averages 32 live frames, not 32 times the held one
        ffRequest = 1;
    }

    void clearFlatField() { ffRequest = 2; }

    void onFrame(ByteBuffer frame) {
        ShortBuffer s = frame.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        s.position(W * H);   // bottom half
        if (!frozen) synchronized (frameLock) {
            s.get(raw);
        }

        // Warm-up: the module sends a constant frame for the first seconds.
        short first = raw[0];
        boolean flat = true;
        for (int i = 1; i < raw.length && flat; i++) flat = raw[i] == first;
        // After the constant phase the module streams a few seconds of uncorrected data: neighbouring
        // pixels differ by ~11 C there, against ~0.15 C once calibrated (measured on a 0bda:5840).
        if (!flat) {
            long d = 0;
            int n = 0;
            for (int i = 0; i + 1 < raw.length; i += 7, n++) d += Math.abs((raw[i] & 0xffff) - (raw[i + 1] & 0xffff));
            flat = d / (64f * n) > 2f;
        }
        warming = flat;
        if (flat) return;

        if (streamReset) { streamReset = false; lo = Float.NaN; eqReady = false; rateN = 0; }
        float a = new float[]{0f, 0.3f, 0.5f, 0.7f}[Math.max(0, Math.min(3, denoise))];
        boolean reset = Float.isNaN(lo);
        for (int i = 0; i < t.length; i++) {
            float c = (raw[i] & 0xffff) / 64f - 273.15f;
            // temporal smoothing, but follow real changes (> 1 C) immediately
            t[i] = reset || a == 0 || Math.abs(c - t[i]) > 1f ? c : a * t[i] + (1 - a) * c;
        }
        int req = ffRequest;
        if (req != 0) {
            ffRequest = 0;
            if (req == 1) { java.util.Arrays.fill(ffSum, 0); flatFieldLeft = 32; }
            else { flatFieldLeft = 0; java.util.Arrays.fill(ff, 0); }
        }
        if (flatFieldLeft > 0) {
            for (int i = 0; i < t.length; i++) ffSum[i] += t[i];
            if (--flatFieldLeft == 0) Pro.flatField(ffSum, 32, ff);
        }

        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        int mnI = 0, mxI = 0;
        for (int i = 0; i < t.length; i++) {
            float v = t[i] - ff[i];
            if (v < mn) { mn = v; mnI = i; }
            if (v > mx) { mx = v; mxI = i; }
        }
        min = mn; max = mx; minI = mnI; maxI = mxI;
        if (!frozen) updateRate(mx);
        // half a degree of hysteresis: noise around the threshold is one alarm, not dozens
        boolean was = alarm;
        over = alarmOn && mx >= alarmC - (over ? 0.5f : 0);
        alarm = over || rateHigh;
        Runnable raised = onAlarm;
        if (alarm && !was && raised != null) raised.run();
        // snapshot: the UI/web threads may add or remove regions meanwhile (size() + iteration could disagree
        // and leave null entries that analyse() and the UIs would trip over)
        int[][] regs = regions.toArray(new int[0][]);
        float[][] rs = new float[regs.length][];
        int ri = 0;
        for (int[] r : regs) {
            float rmn = Float.MAX_VALUE, rmx = -Float.MAX_VALUE;
            double sum = 0;
            for (int y = r[1]; y < r[1] + r[3]; y++)
                for (int x = r[0]; x < r[0] + r[2]; x++) {
                    float v = t[y * W + x] - ff[y * W + x];
                    if (v < rmn) rmn = v;
                    if (v > rmx) rmx = v;
                    sum += v;
                }
            rs[ri++] = new float[]{rmn, rmx, (float) (sum / (r[2] * r[3])), Float.NaN, Float.NaN, -1, Float.NaN, Float.NaN};
        }
        int si = spotY * W + spotX;
        spot = t[si] - ff[si];
        analyse(rs, mn, mx);
        regionStats = rs;
        center = t[(H / 2) * W + W / 2] - ff[(H / 2) * W + W / 2];

        // smoothed color range avoids flicker
        if (rangeLock) { lo = rangeLo; hi = Math.max(rangeHi, rangeLo + 0.5f); }
        else if (reset) { lo = mn; hi = mx; } else { lo += (mn - lo) * 0.2f; hi += (mx - hi) * 0.2f; }
        float span = Math.max(hi - lo, 0.5f);
        eqActive = equalize && !rangeLock;
        if (eqActive) equalizeMap(span);
        publish();
        long now = System.nanoTime();
        if (now < renderUntil) render();   // composite only for the web MJPEG, photos and video
        if (renderUntil == Long.MAX_VALUE) renderUntil = now + 3_000_000_000L;

        if (lastNs != 0) fps = fps * 0.9f + 0.1f * 1e9f / (now - lastNs);
        lastNs = now;
        frames++;
    }

    private boolean eqActive;

    // --- published frame: what the GPU view, the web socket and the composite read -------------
    /** Temperatures (C) after denoise and flat-field, sensor orientation. Guarded by frameLock. */
    final float[] view = new float[W * H];
    /** Contrast curve, palette index (0..255) per bin of [viewLo, viewHi]. Guarded by frameLock. */
    final float[] viewCurve = new float[BINS];
    volatile float viewLo, viewHi = 1;
    volatile boolean viewEq;
    static final int CURVE_BINS = BINS;
    /** Called on the processing thread after each published frame (GPU view, web socket). */
    final java.util.List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    private void publish() {
        synchronized (frameLock) {
            for (int i = 0; i < view.length; i++) view[i] = t[i] - ff[i];
            System.arraycopy(eqMap, 0, viewCurve, 0, BINS);
            viewLo = lo;
            viewHi = Math.max(hi, lo + 0.5f);
            viewEq = eqActive;
            published++;
            if (!"live".equals(phase) && !"disconnected".equals(phase)) phase = "live";
            frameLock.notifyAll();   // web socket clients wait on this
        }
        for (Runnable r : listeners) r.run();
    }

    volatile long published;

    /** Texts drawn over the image, in the system language (Engine sets them): alarm, rising, condensation, mold, humid, no risk, average. */
    volatile String[] words = {"ALARM", "RISING", "condensation", "mold risk", "humid surface (70%)", "no risk: margin over the dew point", "avg"};
    volatile String[] severity = Pro.SEVERITY;

    /** Source state, for the screens: disconnected, connecting, warming or live. */
    volatile String phase = "connecting";

    /** String resource shown over the image while there is no live picture, or 0. */
    int notice() {
        switch (phase) {
            case "disconnected": return R.string.notice_disconnected;
            case "connecting": return R.string.notice_connecting;
            default: return warming || published == 0 ? R.string.warming_up : 0;
        }
    }

    /** Forget the last picture: a new or lost camera must not show a stale frame. */
    void resetStream(String newPhase) {
        synchronized (frameLock) {
            phase = newPhase;
            frozen = false;
            alarm = over = rateHigh = false;   // no camera, no alarm
            jpeg = null;
            warming = true;
            published = 0;
            streamReset = true;   // applied by the processing thread at its next frame, never mid-frame
            frameLock.notifyAll();
        }
        synchronized (pending) { hasPending = false; }   // a queued frame from the old stream must not be shown
        for (Runnable r : listeners) r.run();
    }

    int[] lut() { return buildingOn ? PLASTER : LUTS[palette]; }

    /** The palette the user chose, also while the image is grey. */
    static int[] lut(int palette) { return LUTS[palette]; }

    /** A risk color over the grey image, by the given amount; the surface stays readable through it. */
    static int zone(int grey, int color, float amount) {
        float light = (0.72f + 0.35f * ((grey >> 8) & 255) / 255f) * amount, keep = 1 - amount;
        int r = (int) (((grey >> 16) & 255) * keep + ((color >> 16) & 255) * light);
        int g = (int) (((grey >> 8) & 255) * keep + ((color >> 8) & 255) * light);
        int b = (int) ((grey & 255) * keep + (color & 255) * light);
        return 0xff000000 | Math.min(255, r) << 16 | Math.min(255, g) << 8 | Math.min(255, b);
    }

    static final float WATCH_AMOUNT = 0.22f, RISK_AMOUNT = 0.94f;

    /** Share of the image (0..1) at or above a temperature. */
    float above(float c) {
        int n = 0;
        for (float v : view) if (v >= c) n++;   // read without the lock: a torn frame changes a pixel count, nothing else
        return n / (float) view.length;
    }

    /** Palette index 0..255 for a temperature, through the published contrast curve. */
    float index(float v) {
        float lo = viewLo, span = Math.max(viewHi - lo, 0.5f), f = (v - lo) / span;
        if (!viewEq) return f * 255;
        int b = (int) (f * BINS);
        return viewCurve[b < 0 ? 0 : b >= BINS ? BINS - 1 : b];
    }

    /** Palette index 0..255 for a temperature, through the current contrast curve. */
    private float index(float v, float span) {
        float f = (v - lo) / span;
        if (!eqActive) return f * 255;
        int b = (int) (f * BINS);
        return eqMap[b < 0 ? 0 : b >= BINS ? BINS - 1 : b];
    }

    /**
     * Plateau histogram equalization, as in professional thermal cameras: each bin's count is capped so
     * large uniform areas cannot take the whole palette, then the cumulative histogram becomes the curve.
     * A little linear mapping is mixed in to keep hotter = brighter readable; the curve is smoothed in time.
     */
    private void equalizeMap(float span) {
        java.util.Arrays.fill(hist, 0);
        float lo = this.lo;
        for (int i = 0; i < t.length; i++) {
            int b = (int) ((t[i] - ff[i] - lo) / span * BINS);
            hist[b < 0 ? 0 : b >= BINS ? BINS - 1 : b]++;
        }
        int plateau = Math.max(1, t.length / BINS * 6);
        long total = 0;
        for (int c : hist) total += Math.min(c, plateau);
        long cum = 0;
        for (int b = 0; b < BINS; b++) {
            int c = Math.min(hist[b], plateau);
            float eq = (cum + c / 2f) / total * 255f;
            cum += c;
            float target = 0.85f * eq + 0.15f * (b + 0.5f) / BINS * 255f;
            eqMap[b] = eqReady ? eqMap[b] + (target - eqMap[b]) * 0.3f : target;
        }
        eqReady = true;
    }

    /** The limits that depend only on the air and the outdoor temperature and the humidity: valid without a frame. */
    void updateAir() {
        dewC = (float) Pro.dewPoint(airC, rh);
        moldC = (float) Pro.moldLimit(airC, rh);
        watchC = (float) Pro.watchLimit(airC, rh);
        envelopeValid = Pro.envelopeValid(airC, outC);
        fRsiReq = (float) Pro.fRsi(moldC, airC, outC);
    }

    /** Per-frame figures for the scene and each region (see regionStats). */
    private void analyse(float[][] rs, float mn, float mx) {
        if (buildingOn) {
            fRsiMin = (float) Pro.fRsi(mn, airC, outC);
            coldRh = (float) Pro.surfaceRh(mn, airC, rh);
            dewMargin = mn - dewC;
            spotRh = (float) Pro.surfaceRh(spot, airC, rh);
            for (float[] r : rs) {   // coldest point of the area
                r[3] = (float) Pro.fRsi(r[0], airC, outC);
                r[6] = (float) Pro.surfaceRh(r[0], airC, rh);
            }
            int d = 0, m = 0, w = 0;
            float dc = dewC, mc = moldC, wc = watchC;
            for (int i = 0; i < t.length; i++) {
                float v = t[i] - ff[i];
                if (v <= wc) { w++; if (v <= mc) { m++; if (v <= dc) d++; } }
            }
            dewShare = d / (float) t.length;
            moldShare = m / (float) t.length;
            watchShare = w / (float) t.length;
        }
        if (elecOn) {
            float ref = elecVsAmbient ? airC : rs.length > 0 ? rs[0][1] : Float.NaN;
            for (int i = 0; i < rs.length; i++) {
                if (!elecVsAmbient && i == 0) continue;   // area 1 is the reference
                float dT = rs[i][1] - ref;
                float full = (float) Pro.fullLoadRise(dT, loadPct);
                rs[i][4] = dT;
                rs[i][7] = full;
                rs[i][5] = Pro.severity(full, elecVsAmbient);
            }
        }
    }

    /** Least-squares slope of the max over the last minute, sampled once a second. */
    private void updateRate(float mx) {
        long now = System.nanoTime();
        if (now - rateLastNs < 1_000_000_000L) return;
        rateLastNs = now;
        rateT[rateHead] = now;
        rateV[rateHead] = mx;
        rateHead = (rateHead + 1) % rateT.length;
        if (rateN < rateT.length) rateN++;
        // only the last minute: samples from before a pause (warm-up, unplugged camera) would skew the slope
        while (rateN > 1 && now - rateT[(rateHead - rateN + rateT.length) % rateT.length] > 61_000_000_000L) rateN--;
        if (rateN < 10) { rate = 0; rateHigh = false; return; }
        double st = 0, sv = 0, stt = 0, stv = 0;
        long t0 = rateT[(rateHead - rateN + rateT.length) % rateT.length];
        for (int k = 0; k < rateN; k++) {
            int i = (rateHead - rateN + k + rateT.length) % rateT.length;
            double x = (rateT[i] - t0) / 1e9, y = rateV[i];
            st += x; sv += y; stt += x * x; stv += x * y;
        }
        double slope = (rateN * stv - st * sv) / (rateN * stt - st * st);   // C per second
        rate = (float) (slope * 60);
        rateHigh = rateAlarm > 0 && rate >= rateAlarm;
    }

    private final Overlay overlay = new Overlay(this);
    // composite scratch, reused for every frame (processing thread only)
    private final Bitmap small = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
    private final android.graphics.Matrix toImage = new android.graphics.Matrix();
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);

    /** Composite image (palette + overlays) for the web MJPEG, photos and video; scale adapts to the phone. */
    private void render() {
        long t0 = System.nanoTime();
        renderComposite();
        renderMs = renderMs * 0.9f + 0.1f * (System.nanoTime() - t0) / 1e6f;
        if (renderMs > 30 && SCALE > 2) { SCALE--; renderMs = 15; }
        else if (renderMs < 9 && SCALE < 4 && frames % 250 == 0) { SCALE++; renderMs = 20; }
    }

    private void renderComposite() {
        int[] lut = lut();
        boolean iso = alarmOn, bld = buildingOn;
        float th = alarmC, dew = dewC, mold = moldC, watch = watchC;
        for (int i = 0; i < px.length; i++) {
            float v = view[i];
            if (iso && v >= th) { px[i] = ALARM_COLOR; continue; }
            int k = (int) index(v), c = lut[k < 0 ? 0 : k > 255 ? 255 : k];
            px[i] = !bld || v > watch ? c : v <= dew ? zone(c, CONDENSATION_COLOR, RISK_AMOUNT)
                    : v <= mold ? zone(c, MOLD_COLOR, RISK_AMOUNT) : zone(c, WATCH_COLOR, WATCH_AMOUNT);
        }
        small.setPixels(px, 0, W, 0, 0, W, H);
        int sc = SCALE, q = quarter(), ow = q % 2 == 0 ? W : H, oh = q % 2 == 0 ? H : W;
        Bitmap b = Bitmap.createBitmap(ow * sc, oh * sc, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        toImage.setTranslate(-W / 2f, -H / 2f);   // mirror, turn and scale in one draw
        if (mirror) toImage.postScale(-1, 1);
        toImage.postRotate(90 * q);
        toImage.postScale(sc, sc);
        toImage.postTranslate(ow * sc / 2f, oh * sc / 2f);
        cv.drawBitmap(small, toImage, smooth);
        overlay.draw(cv, sc, 0, 0);
        byte[] j = null;
        if (System.nanoTime() < jpegUntil) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(96 * 1024);
            b.compress(Bitmap.CompressFormat.JPEG, 80, out);
            j = out.toByteArray();
        }
        synchronized (frameLock) {
            bitmap = b;
            if (j != null) jpeg = j;
            frameLock.notifyAll();
        }
    }

    /** Label of an area: the readings, then one line for each active analysis, so it fits the image. */
    java.util.List<String> areaLabel(String readings, float[] st) {
        java.util.List<String> a = new java.util.ArrayList<>();
        a.add(readings);
        if (buildingOn && !Float.isNaN(st[6]))
            a.add(String.format(Locale.US, "RH %.0f%%", st[6]) + (Float.isNaN(st[3]) ? "" : String.format(Locale.US, "  fRsi %.2f", st[3])));
        if (elecOn && st[5] >= 0) {
            a.add("ΔT " + delta(st[4]) + (loadPct < 100 ? ", full load ~" + delta(st[7]) : ""));
            a.add(severity[(int) st[5]]);
        }
        return a;
    }

    /** Readings use the decimal comma where the phone does, with plain digits everywhere. */
    static Locale locale() { return java.text.DecimalFormatSymbols.getInstance().getDecimalSeparator() == ',' ? Locale.ITALY : Locale.US; }

    String fmt(float c) { return String.format(locale(), fahrenheit ? "%.1f°F" : "%.1f°C", fahrenheit ? c * 9 / 5 + 32 : c); }

    /** A temperature difference in the current unit (no +32 offset for Fahrenheit). */
    String delta(float d) { return String.format(locale(), fahrenheit ? "%.1f°F" : "%.1f°C", fahrenheit ? d * 9 / 5 : d); }

    /** Number in the current unit, without the unit. */
    String num(float c) { return String.format(locale(), "%.1f", fahrenheit ? c * 9 / 5 + 32 : c); }

    String json() { return json(new StringBuilder(2048)).toString(); }

    /** Status JSON (without the closing brace), built without String.format: it runs for every frame. */
    StringBuilder json(StringBuilder b) {
        b.append("{\"warming\":").append(warming);
        f(b, ",\"min\":", min, 2); f(b, ",\"max\":", max, 2); f(b, ",\"center\":", center, 2); f(b, ",\"spot\":", spot, 2);
        int mnI = minI, mxI = maxI;
        b.append(",\"minX\":").append(mnI % W).append(",\"minY\":").append(mnI / W)
                .append(",\"maxX\":").append(mxI % W).append(",\"maxY\":").append(mxI / W)
                .append(",\"spotX\":").append(spotX).append(",\"spotY\":").append(spotY);
        f(b, ",\"fps\":", fps, 1); f(b, ",\"camFps\":", camFps, 1);
        b.append(",\"renderScale\":").append(SCALE);
        f(b, ",\"renderMs\":", renderMs, 1); f(b, ",\"viewLo\":", viewLo, 3); f(b, ",\"viewHi\":", viewHi, 3);
        b.append(",\"viewEq\":").append(viewEq).append(",\"phase\":\"").append(phase)
                .append("\",\"palette\":\"").append(PALETTES[palette]).append("\",\"denoise\":").append(denoise)
                .append(",\"quarter\":").append(quarter()).append(",\"mirror\":").append(mirror)
                .append(",\"outW\":").append(outW()).append(",\"outH\":").append(outH())
                .append(",\"equalize\":").append(equalize).append(",\"flatField\":").append(flatFieldLeft > 0)
                .append(",\"frames\":").append(frames)
                .append(",\"frozen\":").append(frozen)
                .append(",\"alarm\":").append(alarm).append(",\"settings\":{\"markMax\":").append(markMax)
                .append(",\"markMin\":").append(markMin).append(",\"markCenter\":").append(markCenter)
                .append(",\"markSpot\":").append(markSpot).append(",\"scaleBar\":").append(scaleBar)
                .append(",\"fahrenheit\":").append(fahrenheit).append(",\"alarmOn\":").append(alarmOn);
        f(b, ",\"alarmC\":", alarmC, 1);
        b.append(",\"rangeLock\":").append(rangeLock);
        f(b, ",\"rangeLo\":", rangeLo, 1); f(b, ",\"rangeHi\":", rangeHi, 1);
        b.append("},\"regions\":");
        regionsJson(b);
        b.append(",\"building\":{\"on\":").append(buildingOn);
        f(b, ",\"airC\":", airC, 1); f(b, ",\"rh\":", rh, 0); f(b, ",\"outC\":", outC, 1);
        f(b, ",\"dewC\":", dewC, 2); f(b, ",\"moldC\":", moldC, 2); f(b, ",\"watchC\":", watchC, 2);
        b.append(",\"fRsiMin\":"); Fmt.fixedOrNull(b, fRsiMin, 3);
        b.append(",\"fRsiReq\":"); Fmt.fixedOrNull(b, fRsiReq, 3);
        b.append(",\"valid\":").append(envelopeValid);
        f(b, ",\"dewShare\":", dewShare, 4); f(b, ",\"moldShare\":", moldShare, 4); f(b, ",\"watchShare\":", watchShare, 4);
        b.append(",\"coldRh\":"); Fmt.fixedOrNull(b, coldRh, 1);
        b.append(",\"dewMargin\":"); Fmt.fixedOrNull(b, dewMargin, 2);
        b.append(",\"spotRh\":"); Fmt.fixedOrNull(b, spotRh, 1);
        b.append("},\"electrical\":{\"on\":").append(elecOn).append(",\"vsAmbient\":").append(elecVsAmbient);
        f(b, ",\"load\":", loadPct, 1);
        b.append('}');
        f(b, ",\"rate\":", rate, 2); f(b, ",\"rateAlarm\":", rateAlarm, 1);
        return b.append(",\"rateHigh\":").append(rateHigh);
    }

    private static void f(StringBuilder b, String key, float v, int d) { Fmt.fixed(b.append(key), v, d); }

    private void regionsJson(StringBuilder b) {
        b.append('[');
        float[][] rs = regionStats;
        int i = 0;
        for (int[] r : regions) {
            if (i > 0) b.append(',');
            float[] st = i < rs.length ? rs[i] : null;
            b.append("{\"x\":").append(r[0]).append(",\"y\":").append(r[1]).append(",\"w\":").append(r[2]).append(",\"h\":").append(r[3]);
            if (st != null) {
                f(b, ",\"min\":", st[0], 2); f(b, ",\"max\":", st[1], 2); f(b, ",\"avg\":", st[2], 2);
                if (!Float.isNaN(st[3])) f(b, ",\"fRsi\":", st[3], 3);
                if (!Float.isNaN(st[6])) f(b, ",\"rh\":", st[6], 1);
                if (st[5] >= 0) {
                    f(b, ",\"dT\":", st[4], 2); f(b, ",\"dTload\":", st[7], 2);
                    b.append(",\"severity\":").append((int) st[5]).append(",\"severityText\":\"").append(Pro.SEVERITY[(int) st[5]]).append('"');
                }
            }
            b.append('}');
            i++;
        }
        b.append(']');
    }

    // palettes: color stops, interpolated to 256 entries
    private static final int[] IRON = {0x000000, 0x1f0a5c, 0x6a0a8a, 0xb5187a, 0xe8452e, 0xf98b0a, 0xfccc2a, 0xffffe0};
    private static final int[] RAINBOW = {0x000080, 0x0000ff, 0x00ffff, 0x00ff00, 0xffff00, 0xff8000, 0xff0000, 0xffffff};
    private static final int[] LAVA = {0x000000, 0x2b0f54, 0x7a1c6b, 0xc8323c, 0xf5751a, 0xfbd23c, 0xffffff};
    private static final int[] ARCTIC = {0x000010, 0x0b2a6f, 0x1f6fbf, 0x5fc8e8, 0xd9f6ff, 0xffd27a, 0xff7a1a};
    private static final int[] MEDICAL = {0x000000, 0x0000aa, 0x00aaaa, 0x00aa00, 0xaaaa00, 0xaa0000, 0xffffff};
    private static final int[][] LUTS = {lut(IRON), lut(RAINBOW), lut(new int[]{0x000000, 0xffffff}), lut(new int[]{0xffffff, 0x000000}),
            lut(LAVA), lut(ARCTIC), lut(MEDICAL), redHot()};
    /** Building diagnostics shows the image in grey: the only colors on it are the risks. */
    private static final int[] PLASTER = lut(new int[]{0x24282b, 0xdde1e3});

    /** Grayscale with the top 15% in red: hot spots stand out on a neutral image. */
    private static int[] redHot() {
        int[] l = new int[256];
        for (int i = 0; i < 256; i++) {
            if (i >= 218) { int r = 180 + (i - 218) * 2; l[i] = 0xff000000 | Math.min(255, r) << 16 | 20 << 8 | 20; }
            else { int g = i * 230 / 218; l[i] = 0xff000000 | g << 16 | g << 8 | g; }
        }
        return l;
    }

    private static int[] lut(int[] stops) {
        int[] l = new int[256];
        for (int i = 0; i < 256; i++) {
            float f = i / 255f * (stops.length - 1);
            int k = Math.min((int) f, stops.length - 2);
            float u = f - k;
            int a = stops[k], b = stops[k + 1];
            int r = (int) (((a >> 16) & 255) * (1 - u) + ((b >> 16) & 255) * u);
            int g = (int) (((a >> 8) & 255) * (1 - u) + ((b >> 8) & 255) * u);
            int bl = (int) ((a & 255) * (1 - u) + (b & 255) * u);
            l[i] = 0xff000000 | r << 16 | g << 8 | bl;
        }
        return l;
    }
}
