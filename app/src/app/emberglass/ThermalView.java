package app.emberglass;

import android.content.Context;
import android.graphics.Canvas;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * The live thermal view, drawn by the GPU: each frame only the temperature field (256x192 floats)
 * goes to a texture; the fragment shader does bicubic upscaling, the contrast curve, the palette,
 * the isotherms, rotation and mirror. Markers and labels are drawn by a transparent view on top,
 * at the display's own resolution. Tilted, the same field becomes a relief (see {@link ReliefGl}).
 */
final class ThermalView extends FrameLayout {
    interface Tap { void onTap(int x0, int y0, int x1, int y1, boolean drag); }

    private final Thermal th;
    private final GLSurfaceView gl;
    private final View marks;
    private final Overlay overlay;
    private final Runnable onFrame;
    private float k = 1, ox, oy;   // letterbox: image px -> view px (UI thread only; the GL thread computes its own)
    private volatile int viewW = 1, viewH = 1;   // set on the UI thread; GPU, overlay and touch all fit from it

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        viewW = Math.max(1, w);
        viewH = Math.max(1, h);
    }
    private float downX, downY, curX, curY;
    private boolean dragging;
    /** Set by the activity: in area mode a drag draws a box, shown live under the finger. */
    volatile boolean areaMode;
    private final android.graphics.Paint band = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final View flash;
    Tap tap;
    /** Called on the UI thread when this phone's GPU refuses the shader: the activity falls back to the CPU view. */
    Runnable onGpuFail;

    // --- zoom: pinch, then drag to move; volatile, the GL thread letterboxes with the same values ---
    private static final float ZOOM_MAX = 6;
    private volatile float zoom = 1, midX, midY;   // midX, midY: displayed-image point in the middle of the view
    private boolean panned;
    private android.widget.Button zoomChip;
    private final android.view.ScaleGestureDetector pinch = new android.view.ScaleGestureDetector(getContext(),
            new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        @Override public boolean onScale(android.view.ScaleGestureDetector d) {
            if (relief) { pose.zoom = Math.max(0.7f, Math.min(2.5f, pose.zoom * d.getScaleFactor())); onFrame.run(); return true; }
            fit();
            float ix = (d.getFocusX() - ox) / k, iy = (d.getFocusY() - oy) / k;   // stays under the fingers
            float z = Math.max(1, Math.min(ZOOM_MAX, zoom * d.getScaleFactor())), kk = k / zoom * z;
            look(z, ix + (viewW / 2f - d.getFocusX()) / kk, iy + (viewH / 2f - d.getFocusY()) / kk);
            return true;
        }
        // snapped here, not in look(): a slow pinch starts with steps smaller than this
        @Override public void onScaleEnd(android.view.ScaleGestureDetector d) { if (!relief && zoom < 1.1f) look(1, 0, 0); }
    });

    private void look(float z, float x, float y) {
        zoom = z;
        midX = x;
        midY = y;
        fit();
        midX = (viewW / 2f - ox) / k;   // the clamped position, so a drag back from an edge answers at once
        midY = (viewH / 2f - oy) / k;
        zoomChip.setText(String.format(java.util.Locale.US, "%.1f×  ✕", zoom));
        zoomChip.setVisibility(zoom > 1 ? VISIBLE : GONE);
        onFrame.run();
    }

    /** The screen has its own readings, scale and verdict around the image. */
    void bare() { overlay.bare = true; }

    // --- relief: drag to turn, pinch to come closer ---
    private final Relief pose = new Relief();
    private volatile boolean reliefBroken;
    private boolean relief;
    private android.animation.ValueAnimator tilting;
    private float turnYaw, turnPitch;
    /** Height of the glass sheet in C, NaN for none; moves there smoothly when it jumps. */
    private volatile float glass = Float.NaN;
    private android.animation.ValueAnimator gliding;
    private float glassTo = Float.NaN;

    boolean isRelief() { return relief; }

    boolean canRelief() { return !reliefBroken; }

    void relief(boolean on, boolean animate) {
        if (on == relief || on && reliefBroken) return;
        relief = on;
        if (on) look(1, 0, 0);
        if (tilting != null) tilting.cancel();
        if (!animate) { pose.tilt = on ? 1 : 0; onFrame.run(); return; }
        tilting = android.animation.ValueAnimator.ofFloat(pose.tilt, on ? 1 : 0).setDuration(1100);
        tilting.addUpdateListener(a -> { pose.tilt = (float) a.getAnimatedValue(); onFrame.run(); });
        tilting.start();
    }

    void glass(float celsius, boolean glide) {
        if (Float.compare(celsius, glassTo) == 0) return;
        glassTo = celsius;
        if (gliding != null) gliding.cancel();
        if (!glide || Float.isNaN(glass) || Float.isNaN(celsius) || !relief) { glass = celsius; onFrame.run(); return; }
        gliding = android.animation.ValueAnimator.ofFloat(glass, celsius).setDuration(500);
        gliding.addUpdateListener(a -> { glass = (float) a.getAnimatedValue(); onFrame.run(); });
        gliding.start();
    }


    private android.widget.Button clearChip, shareChip;

    /**
     * Chips on the image: "Clear areas" while there are areas, "Share photo" for a few seconds after a photo,
     * and the zoom factor while zoomed in (tap = back to the whole image).
     */
    void chips(Runnable clear, Runnable share) {
        int pad = Math.round(14 * getResources().getDisplayMetrics().density);
        LayoutParams lp = new LayoutParams(-2, -2, android.view.Gravity.BOTTOM | android.view.Gravity.START);
        lp.setMargins(pad, 0, 0, pad);
        clearChip = chip(clear, lp);
        clearChip.setText(R.string.btn_clear_areas);
        lp = new LayoutParams(-2, -2, android.view.Gravity.CENTER);
        shareChip = chip(() -> { shareChip.setVisibility(GONE); share.run(); }, lp);
        shareChip.setText(R.string.btn_share);
        lp = new LayoutParams(-2, -2, android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
        lp.setMargins(0, pad, 0, 0);
        zoomChip = chip(() -> look(1, 0, 0), lp);
        zoomChip.setContentDescription(getContext().getString(R.string.desc_zoom_out));
    }

    private final Runnable hideShare = () -> shareChip.setVisibility(GONE);

    void offerShare() {
        shareChip.setVisibility(VISIBLE);
        removeCallbacks(hideShare);
        postDelayed(hideShare, 5000);
    }

    private android.widget.Button chip(Runnable action, LayoutParams lp) {
        android.widget.Button b = new android.widget.Button(getContext());
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Look.strong);
        b.setTextColor(Look.INK);
        b.setStateListAnimator(null);
        b.setBackground(Look.touch(Look.GLASS, 22 * getResources().getDisplayMetrics().density));
        int pad = Math.round(14 * getResources().getDisplayMetrics().density);
        b.setPadding(pad, 0, pad, 0);
        b.setMinHeight(Math.round(44 * getResources().getDisplayMetrics().density));
        b.setVisibility(GONE);
        b.setOnClickListener(v -> action.run());
        addView(b, lp);
        return b;
    }

    void showClearAreas(boolean on) {
        if (clearChip != null && (clearChip.getVisibility() == VISIBLE) != on) clearChip.setVisibility(on ? VISIBLE : GONE);
    }

    /** Camera-style white flash over the image. */
    void flash() {
        flash.animate().cancel();
        flash.setAlpha(0.85f);
        flash.animate().alpha(0).setDuration(260).start();
    }

    ThermalView(Context c, Thermal th, int background) {
        super(c);
        this.th = th;
        overlay = new Overlay(th);
        gl = new GLSurfaceView(c);
        gl.setEGLContextClientVersion(3);
        gl.setPreserveEGLContextOnPause(true);
        gl.setRenderer(new Renderer(background));
        gl.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        marks = new View(c) {
            private final android.graphics.Paint np = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas cv) {
                int n = th.notice();
                if (n != 0) {   // disconnected, connecting or warming: say so in the middle of the viewer
                    np.setColor(Look.INK);
                    np.setTextAlign(android.graphics.Paint.Align.CENTER);
                    np.setTextSize(20 * getResources().getDisplayMetrics().scaledDensity);
                    np.setTypeface(Look.strong);
                    cv.drawText(getResources().getString(n), getWidth() / 2f, getHeight() / 2f, np);
                    return;
                }
                if (pose.tilt > FLAT) {
                    overlay.relief(cv, pose, glass, getResources().getDisplayMetrics().density);
                    return;
                }
                fit();
                overlay.draw(cv, k, ox, oy, zoom);
                if (dragging && areaMode) {   // the box being drawn follows the finger
                    float d = getResources().getDisplayMetrics().density;
                    band.setStyle(android.graphics.Paint.Style.STROKE);
                    band.setStrokeWidth(2 * d);
                    band.setColor(Look.INK);
                    band.setPathEffect(new android.graphics.DashPathEffect(new float[]{8 * d, 6 * d}, 0));
                    cv.drawRect(Math.min(downX, curX), Math.min(downY, curY), Math.max(downX, curX), Math.max(downY, curY), band);
                }
            }
        };
        addView(gl, new LayoutParams(-1, -1));
        addView(marks, new LayoutParams(-1, -1));
        flash = new View(c);
        flash.setBackgroundColor(0xffffffff);
        flash.setAlpha(0);
        addView(flash, new LayoutParams(-1, -1));
        marks.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        flash.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        gl.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setContentDescription(c.getString(R.string.desc_thermal));
        pinch.setQuickScaleEnabled(false);   // a double tap measures twice, it does not zoom
        onFrame = () -> { gl.requestRender(); marks.postInvalidateOnAnimation(); };
        setOnTouchListener(this::touch);
    }

    private boolean attached, active = true, running;

    /** Follows the activity's started state: the GL thread and frame listener only run while visible. */
    void setActive(boolean on) { active = on; sync(); }

    private void sync() {
        boolean run = attached && active;
        if (run == running) return;
        running = run;
        if (run) { th.listeners.add(onFrame); gl.onResume(); }
        else { th.listeners.remove(onFrame); gl.onPause(); }
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; sync(); }

    @Override protected void onDetachedFromWindow() { attached = false; sync(); super.onDetachedFromWindow(); }

    /** Letterbox of the displayed image inside the view, same for the GPU and the overlay. UI thread. */
    private void fit() {
        float[] f = fit(viewW, viewH, uiFit);
        k = f[0]; ox = f[1]; oy = f[2];
    }

    /** {scale, x offset, y offset} of the image letterboxed in a w x h area, written into out; each thread passes its own buffer. */
    private float[] fit(int w, int h, float[] out) {
        float ow = th.outW(), oh = th.outH();
        float kk = Math.min(w / ow, h / oh);
        kk *= zoom;
        out[0] = kk; out[1] = start(w, ow * kk, midX * kk); out[2] = start(h, oh * kk, midY * kk);
        return out;
    }

    /** Where an image side of the given length starts: centered if it fits, else following mid without showing a gap. */
    private static float start(float view, float len, float mid) {
        return len <= view ? (view - len) / 2 : Math.max(view - len, Math.min(0, view / 2 - mid));
    }

    private final float[] uiFit = new float[3];   // UI thread's buffer; the renderer has its own

    private boolean touch(View v, MotionEvent e) {
        pinch.onTouchEvent(e);
        if (relief) return turn(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = curX = e.getX(); downY = curY = e.getY(); dragging = true; panned = false; return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging && zoom > 1 && !areaMode && (panned || far(e))) {   // zoomed in: a drag moves the image
                    panned = true;
                    fit();
                    look(zoom, midX - (e.getX() - curX) / k, midY - (e.getY() - curY) / k);
                }
                if (dragging) { curX = e.getX(); curY = e.getY(); marks.invalidate(); } return true;
            case MotionEvent.ACTION_POINTER_DOWN:   // a second finger: not a tap or a box, drop the gesture
            case MotionEvent.ACTION_CANCEL: dragging = false; marks.invalidate(); return true;
            case MotionEvent.ACTION_UP: break;
            default: return true;
        }
        if (!dragging) return true;   // gesture was cancelled
        dragging = false;
        marks.invalidate();
        if (panned) return true;
        performClick();
        if (tap == null) return true;
        fit();
        tap.onTap(px(downX, ox, th.outW()), px(downY, oy, th.outH()), px(e.getX(), ox, th.outW()), px(e.getY(), oy, th.outH()), far(e));
        return true;
    }

    /** Relief: one finger turns it, a tap measures the point under the finger. */
    private boolean turn(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); turnYaw = pose.yaw; turnPitch = pose.pitch; dragging = true; panned = false; return true;
            case MotionEvent.ACTION_POINTER_DOWN: case MotionEvent.ACTION_CANCEL: dragging = false; return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging || !panned && !far(e)) return true;
                panned = true;
                float d = getResources().getDisplayMetrics().density;
                pose.yaw = Math.max(-1.5f, Math.min(1.5f, turnYaw + (e.getX() - downX) / d * 0.007f));
                pose.pitch = Math.max(0.35f, Math.min(1.22f, turnPitch - (e.getY() - downY) / d * 0.005f));
                onFrame.run();
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging || panned || tap == null) { dragging = false; return true; }
                dragging = false;
                performClick();
                int[] p = overlay.pick(pose, viewW, viewH, e.getX(), e.getY());
                tap.onTap(p[0], p[1], p[0], p[1], false);
                return true;
            default: return true;
        }
    }

    private boolean far(MotionEvent e) {
        return Math.hypot(e.getX() - downX, e.getY() - downY) > 12 * getResources().getDisplayMetrics().density;
    }

    private int px(float v, float o, int n) { return Math.max(0, Math.min(n - 1, (int) ((v - o) / k))); }

    // --- GPU ---------------------------------------------------------------------------

    private static final float FLAT = 0.005f;   // below this tilt the flat, sharper path draws

    private static final String VS = "#version 300 es\n"
            + "in vec2 aPos; in vec2 aUv; out vec2 uv;\n"
            + "void main() { gl_Position = vec4(aPos, 0.0, 1.0); uv = aUv; }\n";

    private static final String FS = "#version 300 es\n"
            + "precision highp float;\n"
            + "uniform highp sampler2D uVals; uniform highp sampler2D uCurve; uniform sampler2D uLut;\n"
            + "uniform float uLo, uHi, uAlarm, uDew, uMold, uWatch; uniform int uEq, uIso, uBld;\n"
            + "uniform vec3 uAlarmC, uDewC, uMoldC, uWatchC;\n"
            + "in vec2 uv; out vec4 o;\n"
            + "float val(ivec2 p) { return texelFetch(uVals, clamp(p, ivec2(0), ivec2(255, 191)), 0).r; }\n"
            + "vec4 cr(float t) { float t2 = t * t, t3 = t2 * t;\n"   // Catmull-Rom weights
            + "  return vec4(-0.5*t3 + t2 - 0.5*t, 1.5*t3 - 2.5*t2 + 1.0, -1.5*t3 + 2.0*t2 + 0.5*t, 0.5*t3 - 0.5*t2); }\n"
            + "float bicubic(vec2 st) {\n"
            + "  vec2 p = st * vec2(256.0, 192.0) - 0.5; vec2 f = fract(p); ivec2 b = ivec2(floor(p));\n"
            + "  vec4 wx = cr(f.x), wy = cr(f.y); float r = 0.0;\n"
            + "  for (int j = 0; j < 4; j++) { float row = 0.0;\n"
            + "    for (int i = 0; i < 4; i++) row += wx[i] * val(b + ivec2(i - 1, j - 1));\n"
            + "    r += wy[j] * row; }\n"
            + "  return r; }\n"
            + "void main() {\n"
            + "  float v = bicubic(uv);\n"
            + "  if (uIso == 1 && v >= uAlarm) { o = vec4(uAlarmC, 1.0); return; }\n"
            + "  float f = clamp((v - uLo) / max(uHi - uLo, 0.5), 0.0, 1.0), idx = f;\n"
            + "  if (uEq == 1) { float x = f * " + Thermal.CURVE_BINS + ".0 - 0.5; float x0 = clamp(floor(x), 0.0, "
            + (Thermal.CURVE_BINS - 1) + ".0);\n"
            + "    float a = texelFetch(uCurve, ivec2(int(x0), 0), 0).r, b = texelFetch(uCurve, ivec2(int(min(x0 + 1.0, "
            + (Thermal.CURVE_BINS - 1) + ".0)), 0), 0).r;\n"
            + "    idx = mix(a, b, clamp(x - x0, 0.0, 1.0)) / 255.0; }\n"
            + "  o = texture(uLut, vec2((idx * 255.0 + 0.5) / 256.0, 0.5));\n"
            + "  if (uBld == 1 && v <= uWatch) { float a = v <= uMold ? " + Thermal.RISK_AMOUNT + " : " + Thermal.WATCH_AMOUNT + ";\n"
            + "    o.rgb = o.rgb * (1.0 - a) + (v <= uDew ? uDewC : v <= uMold ? uMoldC : uWatchC) * (0.72 + 0.35 * o.g) * a; }\n"
            + "}\n";

    private final class Renderer implements GLSurfaceView.Renderer {
        private final int bg;
        // uniform/attribute locations, looked up once per GL context in onSurfaceCreated
        private int uVals, uCurve, uLut, uLo, uHi, uEq, uIso, uAlarm, uBld, uDew, uMold, uAlarmC, uDewC, uMoldC, uWatch, uWatchC, aPos, aUv;
        private final float[] fitBuf = new float[3];
        private int prog, texVals, texCurve, texLut, w, h;
        private int[] lutNow;
        private ReliefGl reliefGl;
        private final FloatBuffer vals = ByteBuffer.allocateDirect(Thermal.W * Thermal.H * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        private final FloatBuffer curve = ByteBuffer.allocateDirect(Thermal.CURVE_BINS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        private final ByteBuffer lut = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.nativeOrder());
        private final FloatBuffer quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

        Renderer(int bg) { this.bg = bg; }

        @Override public void onSurfaceCreated(GL10 unused, EGLConfig cfg) {
            try { prog = link(VS, FS); }
            catch (IllegalStateException e) {   // a driver bug must not crash the app at every start
                android.util.Log.e("emberglass", "GPU view", e);
                prog = 0;
                if (onGpuFail != null) post(onGpuFail);
                return;
            }
            uVals = loc("uVals"); uCurve = loc("uCurve"); uLut = loc("uLut"); uLo = loc("uLo"); uHi = loc("uHi");
            uEq = loc("uEq"); uIso = loc("uIso"); uAlarm = loc("uAlarm"); uBld = loc("uBld"); uDew = loc("uDew");
            uMold = loc("uMold"); uAlarmC = loc("uAlarmC"); uDewC = loc("uDewC"); uMoldC = loc("uMoldC");
            uWatch = loc("uWatch"); uWatchC = loc("uWatchC");
            aPos = GLES30.glGetAttribLocation(prog, "aPos");
            aUv = GLES30.glGetAttribLocation(prog, "aUv");
            int[] t = new int[3];
            GLES30.glGenTextures(3, t, 0);
            texVals = t[0]; texCurve = t[1]; texLut = t[2];
            texture(texVals, GLES30.GL_NEAREST);
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R32F, Thermal.W, Thermal.H, 0, GLES30.GL_RED, GLES30.GL_FLOAT, null);
            texture(texCurve, GLES30.GL_NEAREST);
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R32F, Thermal.CURVE_BINS, 1, 0, GLES30.GL_RED, GLES30.GL_FLOAT, null);
            texture(texLut, GLES30.GL_LINEAR);
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 256, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null);
            lutNow = null;
            reliefGl = null;   // compiled at its first use
        }

        @Override public void onSurfaceChanged(GL10 unused, int width, int height) { w = Math.max(1, width); h = Math.max(1, height); }

        @Override public void onDrawFrame(GL10 unused) {
            GLES30.glViewport(0, 0, w, h);
            float[] f = fit(w, h, fitBuf);   // local letterbox: k/ox/oy belong to the UI thread
            float k = f[0], ox = f[1], oy = f[2];
            GLES30.glClearColor(((bg >> 16) & 255) / 255f, ((bg >> 8) & 255) / 255f, (bg & 255) / 255f, 1);
            GLES30.glDepthMask(true);
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
            if (prog == 0 || th.notice() != 0) return;   // nothing stale on screen
            float lo, hi;
            boolean eq;
            synchronized (th.frameLock) {
                vals.clear(); vals.put(th.view).flip();
                curve.clear(); curve.put(th.viewCurve).flip();
                lo = th.viewLo; hi = th.viewHi; eq = th.viewEq;
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texVals);
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, Thermal.W, Thermal.H, GLES30.GL_RED, GLES30.GL_FLOAT, vals);
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texCurve);
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, Thermal.CURVE_BINS, 1, GLES30.GL_RED, GLES30.GL_FLOAT, curve);
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texLut);
            int[] colors = th.lut();
            if (lutNow != colors) {
                lutNow = colors;
                lut.clear();
                for (int c : colors) lut.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c).put((byte) 255);
                lut.flip();
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 256, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, lut);
            }
            if (pose.tilt > FLAT && !reliefBroken) {
                try {
                    if (reliefGl == null) reliefGl = new ReliefGl();
                    reliefGl.draw(th, pose, glass, w, h);
                    return;
                } catch (IllegalStateException e) {   // the flat view goes on without it
                    android.util.Log.e("emberglass", "relief", e);
                    reliefBroken = true;
                    post(() -> relief(false, false));
                }
            }
            GLES30.glUseProgram(prog);
            GLES30.glUniform1i(uVals, 0); GLES30.glUniform1i(uCurve, 1); GLES30.glUniform1i(uLut, 2);
            GLES30.glUniform1f(uLo, lo); GLES30.glUniform1f(uHi, hi); GLES30.glUniform1i(uEq, eq ? 1 : 0);
            GLES30.glUniform1i(uIso, th.alarmOn ? 1 : 0); GLES30.glUniform1f(uAlarm, th.alarmC);
            GLES30.glUniform1i(uBld, th.buildingOn ? 1 : 0); GLES30.glUniform1f(uDew, th.dewC); GLES30.glUniform1f(uMold, th.moldC); GLES30.glUniform1f(uWatch, th.watchC);
            u3(uAlarmC, Thermal.ALARM_COLOR); u3(uDewC, Thermal.CONDENSATION_COLOR); u3(uMoldC, Thermal.MOLD_COLOR); u3(uWatchC, Thermal.WATCH_COLOR);
            // quad corners: screen (x, y) -> displayed image (0..outW, 0..outH) -> sensor uv, so rotation/mirror is free
            float ow = th.outW(), oh = th.outH();
            float x0 = 2 * ox / w - 1, x1 = 2 * (ox + ow * k) / w - 1, yTop = 1 - 2 * oy / h, yBottom = 1 - 2 * (oy + oh * k) / h;
            quad.clear();
            for (int i = 0; i < 4; i++) {   // strip order: bottom left, bottom right, top left, top right
                float sx = (i & 1) == 0 ? -1 : 1, sy = i < 2 ? -1 : 1;
                float[] s = th.toSensorF(sx < 0 ? 0 : ow, sy < 0 ? oh : 0);
                quad.put(sx < 0 ? x0 : x1).put(sy < 0 ? yBottom : yTop).put(s[0] / Thermal.W).put(s[1] / Thermal.H);
            }
            quad.flip();
            quad.position(0);
            GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 16, quad);
            GLES30.glEnableVertexAttribArray(aPos);
            quad.position(2);
            GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 16, quad);
            GLES30.glEnableVertexAttribArray(aUv);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        }

        private int loc(String n) { return GLES30.glGetUniformLocation(prog, n); }
    }

    static void u3(int loc, int c) {
        GLES30.glUniform3f(loc, ((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f);
    }

    static void texture(int t, int filter) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
    }

    static int link(String vs, String fs) {
        int p = GLES30.glCreateProgram();
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs));
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs));
        GLES30.glLinkProgram(p);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("GL link: " + GLES30.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, src);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("GL shader: " + GLES30.glGetShaderInfoLog(s));
        return s;
    }
}
