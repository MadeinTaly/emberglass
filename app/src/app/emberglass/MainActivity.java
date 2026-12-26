package app.emberglass;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

/**
 * The phone UI. All state lives in {@link Engine}, which outlives this activity while monitoring.
 * The image, the color scale as a ruler, a panel for the mode in use, the modes and the camera buttons.
 */
public class MainActivity extends Activity {
    private static final String NOTE = "note";
    private static final int MEASURE = 0, BUILDING = 1, ELECTRICAL = 2, MONITOR = 3;

    Engine e;
    Thermal th;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ThermalView live;          // GPU view (OpenGL ES 3)
    private ImageView image;           // fallback for phones without ES 3: CPU composite
    private RulerView ruler;
    private LinearLayout panel;
    private ScrollView panelScroll;
    private final TextView[] modes = new TextView[4];
    private TextView flatBtn, reliefBtn, holdBtn, recBtn, areasBtn, notice;
    private View connect, content, history, clearAreas;
    private TextView connectTitle, connectText;
    private ImageView hotLens;
    private Runnable show = () -> { };   // brings the open panel up to date
    private int shownMode = -1;
    private boolean shownRelief, monitorTab, panelOpen = true, picked;
    private boolean landscape, areaMode, visible, started;
    private static boolean relief;      // survives a rotation of the phone
    private static boolean gpuBroken;   // the shader failed on this phone: use the CPU view
    private android.app.Dialog settings, imageSheet, batteryDialog, valueDialog;
    private float downX, downY;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        e = Engine.get(this);
        th = e.th;
        applyWindowFlags();
        buildUi();
        ui.post(refresh);
        askBattery(false);
        // UVC devices need the CAMERA permission (target SDK >= 28) before USB access.
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
        else e.findCamera();
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code != 1) return;
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) e.findCamera();
        else e.setStatus(tr(R.string.st_no_camera_perm));
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        // USB attach while running: without the CAMERA permission the UVC device cannot be opened yet
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) e.findCamera();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        e.uiVisible = true;
        // Foreground services may only be started from the foreground on Android 12+: a monitoring session
        // started from the web page while the app was in the background (or the saved background-stream
        // setting) gets its service and wake locks here. keepAlive catches the start-not-allowed exceptions.
        if (e.busy()) e.keepAlive(true);
        if (live != null) live.setActive(true);
        ui.removeCallbacks(refresh);
        ui.post(refresh);   // back to the full-rate refresh at once
    }

    @Override protected void onStop() {
        started = false;
        e.uiVisible = false;   // alarms become notifications
        if (th.alarmOn || th.rateAlarm > 0) th.frozen = false;   // a held image would keep them silent
        ui.removeCallbacks(refresh);
        if (live != null) live.setActive(false);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        applyWindowFlags();
        Debug.activity = this;
        Debug.ui = this::debugUi;
        ((android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(rotation, ui);
        rotation.onDisplayChanged(android.view.Display.DEFAULT_DISPLAY);
        Updater.check(this);
    }

    /**
     * A 180 degree turn (USB port up) or left/right landscape swap keeps the same screen size, so no
     * configuration change arrives: follow the display rotation directly, each one has its own image rotation.
     */
    private final android.hardware.display.DisplayManager.DisplayListener rotation = new android.hardware.display.DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
        @Override public void onDisplayChanged(int id) {
            int r = getWindowManager().getDefaultDisplay().getRotation();
            if (r != th.displayRot) {
                th.displayRot = r;
                Debug.log("display rotation " + r + " -> image quarter " + th.quarter());
                if (live != null) live.invalidate();
            }
        }
    };

    @Override protected void onPause() {
        visible = false;
        ((android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(rotation);
        if (Debug.activity == this) { Debug.activity = null; Debug.ui = null; }
        super.onPause();
    }

    /** UI actions for end-to-end tests over the debug channel: tab:N, relief, image, settings[:N], areas, back, recreate. */
    private String debugUi(String action) throws Exception {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        String[] out = {"ok"};
        ui.post(() -> {
            try {
                if (action.startsWith("tab:")) mode(Integer.parseInt(action.substring(4)));
                else if (action.equals("relief")) relief(!relief);
                else if (action.equals("image")) showImageSheet();
                else if (action.startsWith("settings")) showSettings(action.length() > 9 ? Integer.parseInt(action.substring(9)) : -1);
                else if (action.equals("areas")) areas();
                else if (action.equals("back")) onBackPressed();
                else if (action.equals("recreate")) buildUi();
                else out[0] = "unknown action " + action;
            } catch (Exception ex) { out[0] = "error: " + ex; }
            done.countDown();
        });
        done.await(3, java.util.concurrent.TimeUnit.SECONDS);
        Debug.log("ui " + action + ": " + out[0]);
        return out[0];
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        for (android.app.Dialog d : new android.app.Dialog[]{settings, imageSheet, batteryDialog, valueDialog}) if (d != null) d.dismiss();
        if (shutter != null) { shutter.release(); shutter = null; }
        if (Debug.activity == this) { Debug.activity = null; Debug.ui = null; }
        // leaving the app stops everything, unless a monitoring session is running
        if (isFinishing() && !e.monitor.active() && !e.backgroundStream) e.shutdown();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (imageSheet != null) imageSheet.dismiss();
        buildUi();   // camera, server and settings live in the engine; only the views are rebuilt
    }

    private void applyWindowFlags() {
        if (e.keepScreenOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** A UI string in the system language; numbers keep the dot decimal of the readings (Locale.US). */
    String tr(int id, Object... args) {
        return args.length == 0 ? getString(id) : String.format(Locale.US, getString(id), args);
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    void safeRun(String name, String v) {
        try { e.run(name, v); } catch (Exception ex) { e.setStatus(ex.getMessage()); }
    }

    // --- layout ------------------------------------------------------------------------

    private boolean gles3() {
        if (gpuBroken) return false;
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        return am.getDeviceConfigurationInfo().reqGlEsVersion >= 0x30000;
    }

    private void buildUi() {
        landscape = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        th.displayRot = getWindowManager().getDefaultDisplay().getRotation();   // each orientation keeps its own image rotation
        getWindow().setStatusBarColor(Look.BG);
        getWindow().setNavigationBarColor(Look.BG);
        if (Build.VERSION.SDK_INT >= 28) {   // the landscape viewfinder uses the notch area too
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = landscape
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            getWindow().setAttributes(lp);
        }
        getWindow().getDecorView().setSystemUiVisibility(landscape
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                : 0);

        FrameLayout viewer = viewer();
        ruler = new RulerView(this, th, landscape);
        ruler.drag = c -> trySet("alarmC", String.format(Locale.US, "%.2f", c));
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panelScroll = new ScrollView(this) {   // the image keeps most of a portrait screen: notes start under the fold
            @Override protected void onMeasure(int w, int h) {
                if (landscape) { super.onMeasure(w, h); return; }
                int most = (int) (getResources().getDisplayMetrics().heightPixels * 0.41f);
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(most, View.MeasureSpec.AT_MOST));
                int fold = panel.getPaddingTop();
                for (int i = 0; i < panel.getChildCount(); i++) {
                    View v = panel.getChildAt(i);
                    if (NOTE.equals(v.getTag())) {
                        super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(Math.min(most, fold + dp(30)), View.MeasureSpec.EXACTLY));
                        return;
                    }
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
                    if (v.getVisibility() != View.GONE) fold += v.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
                }
            }
        };
        panelScroll.setVerticalScrollBarEnabled(false);
        panelScroll.setVerticalFadingEdgeEnabled(true);
        panelScroll.setFadingEdgeLength(dp(24));
        panelScroll.addView(panel);

        int[] names = {R.string.tab_measure, R.string.btn_building, R.string.btn_electrical, R.string.tab_monitor};
        LinearLayout strip = new LinearLayout(this);
        for (int i = 0; i < 4; i++) {
            int n = i;
            modes[i] = button(tr(names[i]), v -> mode(n));
            strip.addView(modes[i], landscape ? new LinearLayout.LayoutParams(-2, dp(44)) : new LinearLayout.LayoutParams(0, dp(44), 1));
        }

        TextView img = tool(R.string.btn_image, R.drawable.ic_image, v -> showImageSheet());
        holdBtn = tool(R.string.btn_freeze, R.drawable.ic_hold, v -> command("freeze", null));
        recBtn = tool(R.string.btn_video, R.drawable.ic_video, v -> onButton("record"));
        areasBtn = tool(R.string.btn_areas, R.drawable.ic_areas, v -> areas());
        View[] tools = {img, holdBtn, shutterButton(), recBtn, areasBtn};

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Look.BG);
        if (landscape) landscapeLayout(root, viewer, strip, tools); else portraitLayout(root, viewer, strip, tools);
        content = root.getChildAt(0);
        connect = connectScreen();
        root.addView(connect, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        shownMode = -1;
        if (relief && live != null) live.relief(true, false);
        ui.removeCallbacks(refresh);
        ui.post(refresh);
    }

    /** The image with what floats on it: settings, flat or relief, and the notices. */
    private FrameLayout viewer() {
        FrameLayout box = new FrameLayout(this);
        if (gles3()) {
            live = new ThermalView(this, th, Look.BG);
            live.tap = this::onImageTap;
            live.setActive(started);
            live.bare();
            live.chips(() -> safeRun("region", "clear"), this::sharePhoto);
            live.onGpuFail = () -> { gpuBroken = true; if (!isDestroyed()) buildUi(); };
            image = null;
            box.addView(live, new FrameLayout.LayoutParams(-1, -1));
        } else {
            live = null;
            image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setOnTouchListener(this::onImageTouch);
            image.setContentDescription(tr(R.string.desc_thermal));
            box.addView(image, new FrameLayout.LayoutParams(-1, -1));
        }
        clearAreas = null;
        if (live == null) {   // the GPU view has its own chip
            TextView c = button(tr(R.string.btn_clear_areas), v -> safeRun("region", "clear"));
            c.setBackground(Look.touch(Look.GLASS, dp(22)));
            c.setPadding(dp(14), 0, dp(14), 0);
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, dp(44), Gravity.BOTTOM | Gravity.START);
            at.setMargins(dp(14), 0, 0, dp(14));
            box.addView(c, at);
            clearAreas = c;
        }
        ImageView set = new ImageView(this);
        set.setImageResource(R.drawable.ic_settings);
        set.setScaleType(ImageView.ScaleType.CENTER);
        set.setBackground(Look.touch(Look.GLASS, dp(22)));
        set.setContentDescription(tr(R.string.btn_settings));
        set.setOnClickListener(v -> showSettings(-1));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.START);
        lp.setMargins(dp(14), dp(14), 0, 0);
        box.addView(set, lp);
        if (live != null) {
            LinearLayout two = new LinearLayout(this);
            two.setBackground(Look.shape(Look.GLASS, dp(22)));
            flatBtn = button(tr(R.string.view_flat), v -> relief(false));
            reliefBtn = button(tr(R.string.view_relief), v -> relief(true));
            for (TextView b : new TextView[]{flatBtn, reliefBtn}) { b.setPadding(dp(16), 0, dp(16), 0); two.addView(b, new LinearLayout.LayoutParams(-2, dp(44))); }
            lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            lp.setMargins(0, dp(14), dp(14), 0);
            box.addView(two, lp);
        }
        notice = text(14, Look.INK);
        notice.setTypeface(Look.strong);
        notice.setGravity(Gravity.CENTER);
        notice.setBackground(Look.shape(Look.GLASS, dp(14)));
        notice.setPadding(dp(14), dp(7), dp(14), dp(7));
        lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.setMargins(dp(14), 0, dp(14), dp(66));
        box.addView(notice, lp);
        return box;
    }

    private void portraitLayout(FrameLayout root, View viewer, LinearLayout strip, View[] tools) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(viewer, new LinearLayout.LayoutParams(-1, 0, 1));
        col.addView(ruler, new LinearLayout.LayoutParams(-1, dp(44)));
        col.addView(panelScroll, new LinearLayout.LayoutParams(-1, -2));
        strip.setBackground(Look.shape(Look.PANEL, dp(22)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(44));
        lp.setMargins(dp(14), dp(10), dp(14), dp(6));
        col.addView(strip, lp);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (View t : tools) {
            if (t instanceof TextView) row.addView(t, new LinearLayout.LayoutParams(0, dp(60), 1));
            else row.addView(t, new LinearLayout.LayoutParams(dp(72), dp(72)));
        }
        lp = new LinearLayout.LayoutParams(-1, dp(76));
        lp.setMargins(dp(8), 0, dp(8), dp(10));
        col.addView(row, lp);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
    }

    private LinearLayout side;   // landscape: the readings on the left

    /** Landscape is a camera: readings and modes on the left, the scale and the buttons on the right, the panel over the image. */
    private void landscapeLayout(FrameLayout root, FrameLayout viewer, LinearLayout strip, View[] tools) {
        LinearLayout row = new LinearLayout(this);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(dp(14), dp(12), 0, dp(8));
        side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        left.addView(side, new LinearLayout.LayoutParams(-1, 0, 1));
        strip.setOrientation(LinearLayout.VERTICAL);
        for (TextView m : modes) { m.setPadding(dp(14), 0, dp(14), 0); m.getLayoutParams().height = dp(42); }
        left.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        row.addView(left, new LinearLayout.LayoutParams(dp(138), -1));
        row.addView(viewer, new LinearLayout.LayoutParams(0, -1, 1));
        row.addView(ruler, new LinearLayout.LayoutParams(dp(56), -1));
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.CENTER_HORIZONTAL);
        right.setPadding(0, dp(8), dp(4), dp(8));
        for (int i = 0; i < tools.length; i++) {
            right.addView(tools[i], tools[i] instanceof TextView ? new LinearLayout.LayoutParams(-1, dp(54)) : new LinearLayout.LayoutParams(dp(68), dp(68)));
            if (i < tools.length - 1) right.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        }
        row.addView(right, new LinearLayout.LayoutParams(dp(88), -1));
        panelScroll.setBackground(Look.shape(0xe61e2123, dp(16)));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(320), -1, Gravity.END);
        lp.topMargin = dp(66);   // under the flat/relief switch
        viewer.addView(panelScroll, lp);
        root.addView(row, new FrameLayout.LayoutParams(-1, -1));
        // the image may run under a notch or a camera hole, readings and buttons may not
        if (Build.VERSION.SDK_INT >= 28) root.setOnApplyWindowInsetsListener((v, in) -> {
            android.view.DisplayCutout cut = in.getDisplayCutout();
            row.setPadding(cut == null ? 0 : cut.getSafeInsetLeft(), 0, cut == null ? 0 : cut.getSafeInsetRight(), 0);
            return in;
        });
    }

    /** Until there is an image: the lens, cold while no camera is there and glowing while it calibrates. */
    private View connectScreen() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable light = new android.graphics.drawable.GradientDrawable();
        light.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        light.setColors(new int[]{0xff434a4f, 0xff2c3134, Look.BG});
        light.setGradientCenter(0.34f, 0.22f);
        light.setGradientRadius(Math.max(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels) * 0.75f);
        box.setBackground(light);
        box.setClickable(true);   // nothing underneath answers
        FrameLayout lens = new FrameLayout(this);
        ImageView cold = new ImageView(this);
        hotLens = new ImageView(this);
        cold.setImageResource(R.drawable.lens_cold);
        hotLens.setImageResource(R.drawable.lens_hot);
        hotLens.setAlpha(0f);
        for (ImageView v : new ImageView[]{cold, hotLens}) { v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); lens.addView(v, new FrameLayout.LayoutParams(-1, -1)); }
        LinearLayout.LayoutParams lp = landscape ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1);
        lp.setMargins(dp(24), dp(24), dp(24), dp(12));
        box.addView(lens, lp);

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(24), 0, dp(24), dp(20));
        connectTitle = text(32, Look.INK);
        connectTitle.setTypeface(Look.strong);
        connectTitle.setMinLines(landscape ? 1 : 2);
        connectTitle.setGravity(Gravity.BOTTOM);
        connectText = text(16, Look.MUTED);
        connectText.setMinLines(3);
        words.addView(connectTitle);
        words.addView(connectText);
        TextView help = button(tr(R.string.connect_help), v -> new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.connect_help).setMessage(tr(R.string.help_text, e.status)).setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.battery_app_settings, (d, w) -> openAppSettings()).show());
        help.setBackground(Look.touch(Look.RAISED, dp(26)));
        lp = new LinearLayout.LayoutParams(-1, dp(52));
        lp.topMargin = dp(20);
        words.addView(help, lp);
        TextView set = button(tr(R.string.btn_settings), v -> showSettings(-1));
        set.setTextColor(Look.MUTED);
        lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(4);
        words.addView(set, lp);
        history = button(tr(R.string.tab_monitor), v -> { if (mode() != MONITOR) mode(MONITOR); update(); });
        words.addView(history, new LinearLayout.LayoutParams(-1, dp(48)));
        box.addView(words, landscape ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    /** The white shutter. */
    private View shutterButton() {
        ImageView b = new ImageView(this);
        android.graphics.drawable.GradientDrawable ring = Look.shape(0, dp(36)), disc = Look.shape(Look.INK, dp(36));
        ring.setStroke(dp(3), Look.INK);
        android.graphics.drawable.LayerDrawable face = new android.graphics.drawable.LayerDrawable(new Drawable[]{ring, disc});
        face.setLayerInset(1, dp(7), dp(7), dp(7), dp(7));
        b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x66000000), face, Look.shape(Look.INK, dp(36))));
        b.setFocusable(true);
        b.setContentDescription(tr(R.string.desc_photo));
        b.setOnClickListener(v -> onButton("photo"));
        return b;
    }

    /** An icon over its name. */
    private TextView tool(int label, int icon, View.OnClickListener l) {
        TextView t = button(tr(label), l);
        t.setTypeface(Look.text);
        t.setPadding(0, dp(6), 0, dp(4));
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawablePadding(dp(4));
        oneLine(t, 12);
        return t;
    }

    TextView button(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(Look.INK);
        b.setTypeface(Look.strong);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Look.touch(0, dp(22)));
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setFocusable(true);
        oneLine(b, 14);
        b.setOnClickListener(l);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View v, android.view.accessibility.AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(v, n);
                n.setClassName("android.widget.Button");
            }
        });
        return b;
    }

    /** Small screens, large system fonts and long words shrink the label instead of cutting it. */
    private void oneLine(TextView t, int sp) {
        t.setTextSize(sp);
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(dp(8), Math.max(dp(9), Math.round(sp * getResources().getDisplayMetrics().scaledDensity)),
                1, android.util.TypedValue.COMPLEX_UNIT_PX);
    }

    TextView text(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(sp);
        t.setTypeface(Look.text);
        t.setFontFeatureSettings("tnum");
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    /** Chosen: light with dark text; not chosen: the given color. */
    private void chosen(TextView b, boolean on, int off, float radius) {
        if (b == null || b.isSelected() == on && b.getTag() != null) return;
        b.setTag(Boolean.TRUE);
        b.setSelected(on);
        b.setTextColor(on ? Look.BG : Look.INK);
        b.setBackground(Look.touch(on ? Look.INK : off, radius));
        for (Drawable d : b.getCompoundDrawables()) if (d != null) d.mutate().setTint(on ? Look.BG : Look.INK);
    }

    private static void set(TextView t, CharSequence s) { if (!s.toString().contentEquals(t.getText())) t.setText(s); }

    private static void show(View v, boolean on) { if ((v.getVisibility() == View.VISIBLE) != on) v.setVisibility(on ? View.VISIBLE : View.GONE); }

    // --- modes ---------------------------------------------------------------------------

    /** The mode on screen. Building and electrical are engine settings, the web page may switch them too. */
    private int mode() { return monitorTab ? MONITOR : th.buildingOn ? BUILDING : th.elecOn ? ELECTRICAL : MEASURE; }

    /** Opens a mode; the open one again closes its panel, for the largest image. */
    private void mode(int m) {
        if (m == mode()) panelOpen = !panelOpen;
        else {
            panelOpen = true;
            monitorTab = m == MONITOR;
            if (m != MONITOR) {
                trySet("buildingOn", m == BUILDING ? "1" : "0");
                trySet("elecOn", m == ELECTRICAL ? "1" : "0");
            }
        }
        shownMode = -1;
        update();
    }

    private void relief(boolean on) {
        if (live == null || on && !live.canRelief()) return;
        relief = on;
        if (on) areaMode = false;
        live.relief(on, true);
        shownMode = -1;
        update();
    }

    private void areas() {
        if (!areaMode && relief) relief(false);   // boxes are drawn on the flat image
        areaMode = !areaMode;
    }

    private void buildPanel(int mode) {
        panel.removeAllViews();
        panel.setPadding(dp(20), dp(landscape ? 12 : 4), dp(20), dp(landscape ? 12 : 0));
        if (side != null && landscape) { side.removeAllViews(); sideReadings(); }
        if (landscape) {   // over the relief only a small panel at the bottom, over the flat image the whole side
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panelScroll.getLayoutParams();
            lp.height = mode == MEASURE ? -2 : -1;
            lp.gravity = Gravity.END | (mode == MEASURE ? Gravity.BOTTOM : Gravity.TOP);
            panelScroll.requestLayout();
        }
        Runnable readings = show;
        if (!landscape) readings = () -> { };
        show(panelScroll, panelOpen && !(landscape && mode == MEASURE && !relief));
        switch (mode) {
            case BUILDING: buildingPanel(); break;
            case ELECTRICAL: electricalPanel(); break;
            case MONITOR: monitorPanel(); break;
            default: if (relief) thresholdPanel(); else if (!landscape) measurePanel(); else show = () -> { };
        }
        Runnable mine = show, more = readings;
        show = () -> { more.run(); mine.run(); };
        panelScroll.scrollTo(0, 0);
    }

    private TextView figure(LinearLayout to, int sp) {
        TextView v = text(sp, Look.INK);
        v.setTypeface(Look.figure);
        v.setIncludeFontPadding(false);
        v.setLineSpacing(0, 1);
        v.setMaxLines(1);
        to.addView(v);
        return v;
    }

    private String unit() { return th.fahrenheit ? " °F" : " °C"; }

    /** A large figure with a small unit. */
    private CharSequence large(String number) {
        android.text.SpannableString s = new android.text.SpannableString(number + unit());
        s.setSpan(new android.text.style.RelativeSizeSpan(0.32f), number.length(), s.length(), 0);
        s.setSpan(new android.text.style.ForegroundColorSpan(Look.MUTED), number.length(), s.length(), 0);
        return s;
    }

    private boolean on() { return th.frames > 0 && !th.warming; }

    private String num(float c) { return on() ? th.num(c) : "--"; }

    private LinearLayout column() { LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL); return c; }

    /** Label, dot in the color the palette gives to the reading, reading. */
    private TextView[] stat(LinearLayout to, int label) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView dot = new TextView(this), l = text(14, Look.MUTED), v = text(20, Look.INK);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(10), dp(10));
        lp.rightMargin = dp(9);
        r.addView(dot, lp);
        l.setText(label);
        r.addView(l, new LinearLayout.LayoutParams(-2, -2));
        l.setMinWidth(dp(50));
        v.setTypeface(Look.strong);
        v.setIncludeFontPadding(false);
        r.addView(v);
        lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(5);
        to.addView(r, lp);
        return new TextView[]{dot, v};
    }

    private void stat(TextView[] s, float c) {
        set(s[1], num(c));
        int i = Math.max(0, Math.min(255, (int) th.index(c))), color = th.lut()[i];
        if (s[0].getTag() instanceof Integer && (int) s[0].getTag() == color) return;
        s[0].setTag(color);
        android.graphics.drawable.GradientDrawable g = Look.shape(color, dp(5));
        g.setStroke(1, 0x80ffffff);
        s[0].setBackground(g);
    }

    /** Portrait, flat image: the measured point large, the extremes beside it. */
    private void measurePanel() {
        LinearLayout row = new LinearLayout(this), left = column(), right = column();
        row.setGravity(Gravity.BOTTOM);
        TextView label = text(14, Look.MUTED);
        label.setText(R.string.lbl_spot);
        left.addView(label);
        TextView hero = figure(left, 64);
        oneLine(hero, 64);
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        TextView[] max = stat(right, R.string.lbl_max), min = stat(right, R.string.lbl_min), mid = stat(right, R.string.lbl_center);
        row.addView(right);
        panel.addView(row, new LinearLayout.LayoutParams(-1, dp(94)));
        TextView areas = areaLines();
        show = () -> {
            set(hero, large(num(th.spot)));
            stat(max, th.max); stat(min, th.min); stat(mid, th.center);
            areaLines(areas);
        };
    }

    /** Landscape: the readings stay on the left in every mode. */
    private void sideReadings() {
        TextView label = text(14, Look.MUTED);
        label.setText(R.string.lbl_spot);
        side.addView(label);
        TextView hero = figure(side, 42);
        oneLine(hero, 42);
        TextView[] max = stat(side, R.string.lbl_max), min = stat(side, R.string.lbl_min), mid = stat(side, R.string.lbl_center);
        show = () -> { set(hero, num(th.spot)); stat(max, th.max); stat(min, th.min); stat(mid, th.center); };
    }

    /** Relief: the glass is the alarm threshold. */
    private void thresholdPanel() {
        LinearLayout row = new LinearLayout(this), left = column(), right = column();
        row.setGravity(Gravity.BOTTOM);
        TextView label = text(14, Look.MUTED);
        label.setText(R.string.set_threshold);
        left.addView(label);
        TextView hero = figure(left, landscape ? 48 : 64);
        oneLine(hero, landscape ? 48 : 64);
        hero.setOnClickListener(v -> askValue(tr(R.string.set_threshold), "alarmC", th.alarmC, true));
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        right.setGravity(Gravity.END);
        TextView share = text(14, Look.MUTED);
        right.addView(share, new LinearLayout.LayoutParams(-2, -2));
        TextView alarm = button("", v -> { trySet("alarmOn", th.alarmOn ? "0" : "1"); if (th.alarmOn) askNotifications(); });
        alarm.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_alarm, 0, 0, 0);
        alarm.setCompoundDrawablePadding(dp(7));
        alarm.setPadding(dp(12), 0, dp(16), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(44));
        lp.topMargin = dp(8);
        right.addView(alarm, lp);
        row.addView(right);
        panel.addView(row, new LinearLayout.LayoutParams(-1, landscape ? -2 : dp(94)));
        TextView areas = areaLines();
        show = () -> {
            set(hero, large(th.num(th.alarmC)));
            set(share, tr(R.string.above_glass) + "  " + (on() ? percent(th.above(th.alarmC)) : "--"));
            set(alarm, tr(th.alarmOn ? R.string.alarm_active : R.string.alarm_set));
            chosen(alarm, th.alarmOn, Look.RAISED, dp(22));
            areaLines(areas);
        };
    }

    private static String percent(float share) { return String.format(Thermal.locale(), share < 0.1f ? "%.1f\u00a0%%" : "%.0f\u00a0%%", share * 100); }

    private TextView title() {
        TextView t = text(23, Look.INK);
        t.setTypeface(Look.strong);
        t.setLineSpacing(0, 1);
        panel.addView(t);
        return t;
    }

    private TextView note(int sp, int color, int top) {
        TextView t = text(sp, color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        panel.addView(t, lp);
        return t;
    }

    /** One line per area; hidden while there are none. */
    private TextView areaLines() { return note(13, Look.MUTED, 8); }

    private void areaLines(TextView t) {
        float[][] rs = th.regionStats;
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < rs.length; i++) {
            if (i > 0) s.append('\n');
            s.append(tr(R.string.region_line, i + 1, th.num(rs[i][0]), th.num(rs[i][1]), th.num(rs[i][2])));
            if (!Float.isNaN(rs[i][6])) s.append(tr(R.string.region_rh, percent(rs[i][6] / 100)));
            if (th.buildingOn && !Float.isNaN(rs[i][3])) s.append(String.format(Thermal.locale(), "  fRsi %.2f", rs[i][3])).append(rs[i][3] < th.fRsiReq ? tr(R.string.risk) : "");
            if (th.elecOn && !Float.isNaN(rs[i][4])) s.append("  ΔT ").append(th.delta(rs[i][4])).append(th.loadPct < 100 && !Float.isNaN(rs[i][7]) ? " (" + tr(R.string.e_full, th.delta(rs[i][7])).trim() + ")" : "")
                    .append(": ").append(getResources().getStringArray(R.array.severity)[Math.max(0, (int) rs[i][5])]);
        }
        set(t, s);
        show(t, s.length() > 0);
    }

    // values set with the ring: one is chosen, the ring turns it
    private static final String[] AIR = {"airC", "rh", "outC"}, LOAD = {"load"}, LOAD_AIR = {"load", "airC"};
    private String turning = "rh";

    private float value(String key) { return key.equals("airC") ? th.airC : key.equals("rh") ? th.rh : key.equals("outC") ? th.outC : th.loadPct; }

    private int valueName(String key) { return key.equals("airC") ? R.string.pro_air : key.equals("rh") ? R.string.pro_rh : key.equals("outC") ? R.string.pro_out : R.string.pro_load; }

    private static boolean isTemp(String key) { return key.endsWith("C"); }

    /** Buttons for the values and the ring under them; tap the chosen value again to type it. */
    private Runnable values(String[] keys) {
        LinearLayout row = new LinearLayout(this);
        TextView[] b = new TextView[keys.length];
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            b[i] = button("", v -> { if (turning.equals(key)) askValue(tr(valueName(key)), key, value(key), isTemp(key)); else turning = key; });
            b[i].setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
            b[i].setTextSize(13);
            b[i].setMaxLines(2);
            b[i].setTypeface(Look.text);
            b[i].setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b[i].setPadding(dp(12), 0, dp(6), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1);
            if (i > 0) lp.leftMargin = dp(8);
            row.addView(b[i], lp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        panel.addView(row, lp);
        DialView dial = new DialView(this);
        dial.turn = v -> trySet(turning, String.format(Locale.US, "%.2f", isTemp(turning) && th.fahrenheit ? (v - 32) * 5 / 9 : v));
        lp = new LinearLayout.LayoutParams(-1, dp(58));
        lp.topMargin = dp(8);
        panel.addView(dial, lp);
        return () -> {
            if (!java.util.Arrays.asList(keys).contains(turning)) turning = keys[0].equals("airC") ? "rh" : keys[0];
            for (int i = 0; i < keys.length; i++) {
                String name = tr(valueName(keys[i])), val = isTemp(keys[i]) ? th.num(value(keys[i])) + unit() : Math.round(value(keys[i])) + " %";
                if (!(name + "\n" + val).contentEquals(b[i].getText())) {
                    android.text.SpannableString s = new android.text.SpannableString(name + "\n" + val);
                    s.setSpan(new android.text.style.AbsoluteSizeSpan(17, true), name.length() + 1, s.length(), 0);
                    s.setSpan(new Face(Look.strong), name.length() + 1, s.length(), 0);
                    b[i].setText(s);
                }
                chosen(b[i], keys[i].equals(turning), Look.PANEL, dp(12));
            }
            boolean f = th.fahrenheit;
            if (turning.equals("load")) dial.scale(tr(R.string.pro_load), 10, 100, 1, 10);
            else if (turning.equals("rh")) dial.scale(tr(R.string.pro_rh), 1, 100, 1, 10);
            else dial.scale(tr(valueName(turning)), f ? -40 : -40, f ? 140 : 60, f ? 1 : 0.5f, f ? 10 : 5);
            dial.value(isTemp(turning) && f ? value(turning) * 9 / 5 + 32 : value(turning));
        };
    }

    /** A typeface inside a line of text (the platform's own span needs Android 9). */
    private static final class Face extends android.text.style.MetricAffectingSpan {
        private final android.graphics.Typeface t;
        Face(android.graphics.Typeface t) { this.t = t; }
        @Override public void updateDrawState(android.text.TextPaint p) { p.setTypeface(t); }
        @Override public void updateMeasureState(android.text.TextPaint p) { p.setTypeface(t); }
    }

    /** Verdict first, then why, then the air it depends on. */
    private void buildingPanel() {
        TextView verdict = title(), detail = note(14, Look.MUTED, 4), keys = note(13, Look.INK, 6);
        Runnable values = values(AIR);
        TextView humid = note(13, Look.MUTED, 10), areas = areaLines(), help = note(13, Look.MUTED, 12);
        humid.setTag(NOTE);
        help.setText(R.string.set_building_help);
        help.setPadding(0, 0, 0, dp(12));
        help.setTag(NOTE);
        show = () -> {
            values.run();
            areaLines(areas);
            android.text.SpannableStringBuilder k = new android.text.SpannableStringBuilder();
            key(k, Thermal.CONDENSATION_COLOR, tr(R.string.key_dew, th.fmt(th.dewC)));
            k.append("    ");
            key(k, Thermal.MOLD_COLOR, tr(R.string.key_mold, th.fmt(th.moldC)));
            set(keys, k);
            if (!on() || Float.isNaN(th.dewMargin)) { set(verdict, "--"); set(detail, ""); set(humid, ""); return; }
            set(humid, tr(R.string.b_humid, percent(th.coldRh / 100), percent(th.spotRh / 100)));
            set(verdict, tr(th.dewShare > 0 ? R.string.v_dew : th.moldShare > 0 ? R.string.v_mold : th.watchShare > 0 ? R.string.v_watch : R.string.v_ok));
            set(detail, (th.moldShare > 0 ? tr(R.string.b_mold, percent(th.moldShare)) : th.watchShare > 0 ? tr(R.string.b_watch, percent(th.watchShare))
                    : tr(R.string.b_margin, th.delta(th.dewMargin))) + " "
                    + (th.envelopeValid && !Float.isNaN(th.fRsiMin) ? tr(R.string.b_frsi, two(th.fRsiMin), two(th.fRsiReq)) : tr(R.string.b_invalid)));
        };
    }

    private static String two(float v) { return String.format(Thermal.locale(), "%.2f", v); }

    private static void key(android.text.SpannableStringBuilder s, int color, String label) {
        int at = s.length();
        s.append("● ").append(label);
        s.setSpan(new android.text.style.ForegroundColorSpan(color), at, at + 1, 0);
    }

    /** Verdict on the worst area, the severity scale, what it is compared with. */
    private void electricalPanel() {
        TextView verdict = title(), detail = note(14, Look.MUTED, 4);
        LinearLayout scale = new LinearLayout(this);
        View[] steps = new View[4];
        for (int i = 0; i < 4; i++) {
            steps[i] = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(8), 1);
            if (i > 0) lp.leftMargin = dp(4);
            scale.addView(steps[i], lp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        panel.addView(scale, lp);
        LinearLayout ref = new LinearLayout(this);
        ref.setBackground(Look.shape(Look.PANEL, dp(22)));
        TextView area = button(tr(R.string.ref_area1), v -> trySet("elecRef", "area1")), air = button(tr(R.string.pro_air), v -> trySet("elecRef", "ambient"));
        area.setContentDescription(tr(R.string.set_ref_area1));
        air.setContentDescription(tr(R.string.set_ref_ambient));
        ref.addView(area, new LinearLayout.LayoutParams(0, dp(44), 1));
        ref.addView(air, new LinearLayout.LayoutParams(0, dp(44), 1));
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        panel.addView(ref, lp);
        boolean vsAir = th.elecVsAmbient;
        Runnable values = values(vsAir ? LOAD_AIR : LOAD);
        TextView areas = areaLines(), rising = note(13, Look.MUTED, 8), help = note(13, Look.MUTED, 12);
        areas.setTag(NOTE);
        rising.setTag(NOTE);
        help.setText(R.string.set_elec_help);
        help.setPadding(0, 0, 0, dp(12));
        help.setTag(NOTE);
        int[] level = {-1};
        show = () -> {
            if (th.elecVsAmbient != vsAir) { shownMode = -1; return; }   // the ambient air joins or leaves the values
            values.run();
            areaLines(areas);
            show(rising, on() && th.rateAlarm > 0);
            set(rising, tr(R.string.e_rate, th.delta(th.rate)));
            chosen(area, !vsAir, 0, dp(22));
            chosen(air, vsAir, 0, dp(22));
            float[][] rs = th.regionStats;
            int worst = -1;
            for (int i = 0; i < rs.length; i++) if (!Float.isNaN(rs[i][4]) && (worst < 0 || rs[i][4] > rs[worst][4])) worst = i;
            int sev = worst < 0 ? 0 : Math.max(0, (int) rs[worst][5]);
            if (worst < 0) {
                set(verdict, tr(R.string.e_mark));
                set(detail, tr(rs.length == 1 && !vsAir ? R.string.elec_need_second : R.string.elec_no_areas).trim());
            } else {
                String than = tr(vsAir ? R.string.e_vs_air : R.string.e_vs_area);
                set(verdict, getResources().getStringArray(R.array.severity_title)[sev]);
                set(detail, rs[worst][4] <= 0 ? tr(R.string.e_level, worst + 1, than) : tr(R.string.e_detail, worst + 1, th.delta(rs[worst][4]), than)
                        + (th.loadPct < 100 ? " " + tr(R.string.e_full, th.delta(rs[worst][7])) + (th.loadPct < 40 ? " " + tr(R.string.e_rough) : "") : ""));
            }
            if (sev == level[0]) return;
            level[0] = sev;
            for (int i = 0; i < 4; i++) steps[i].setBackground(Look.shape(i < sev ? Look.INK : Look.LINE, dp(4)));
            scale.setContentDescription(tr(R.string.desc_severity, sev));
        };
    }

    private void monitorPanel() {
        TextView head = title(), sub = note(14, Look.MUTED, 2);
        TrendView trend = new TrendView(this, e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(landscape ? 150 : 172));
        lp.topMargin = dp(6);
        panel.addView(trend, lp);
        TextView go = button("", v -> onButton("monitor"));
        go.setBackground(Look.touch(Look.RAISED, dp(24)));
        lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(8);
        panel.addView(go, lp);
        long[] shown = {-1};
        show = () -> {
            boolean run = e.monitor.active();
            long min = (System.currentTimeMillis() - e.monitor.startMs()) / 60000;
            set(head, run ? tr(R.string.m_running, min < 60 ? min + " min" : min / 60 + " h " + min % 60 + " min") : tr(R.string.m_idle));
            set(sub, run ? tr(R.string.monitor_active, e.monitor.rows(), e.monitor.intervalSec) : tr(R.string.monitor_idle));
            set(go, tr(run ? R.string.btn_stop_monitoring : R.string.btn_start_monitoring));
            // samples arrive every intervalSec, not at the refresh rate of the readings
            long key = e.monitor.rows() * 64L + th.regionStats.length * 4 + (th.fahrenheit ? 2 : 0) + (run ? 1 : 0) + (th.alarmOn ? Float.floatToIntBits(th.alarmC) * 1024L : 0);
            if (key != shown[0]) { shown[0] = key; trend.invalidate(); }
        };
    }

    /** Types a value exactly: the ring and the ruler are quick, a number is precise. */
    private void askValue(String label, String key, float now, boolean temp) {
        LinearLayout box = column();
        box.setPadding(dp(22), dp(18), dp(22), dp(4));
        boolean f = th.fahrenheit;
        EditText in = field(box, label + (temp ? unit() : " %"), String.format(Locale.US, temp ? "%.1f" : "%.0f", temp && f ? now * 9 / 5 + 32 : now),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | (temp ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(box).setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show();
        valueDialog = d;
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        in.requestFocus();
        in.selectAll();
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {   // stays open on a bad value
            try {
                float x = Float.parseFloat(in.getText().toString().replace(',', '.'));
                e.applySetting(key, String.format(Locale.US, "%.2f", temp && f ? (x - 32) * 5 / 9 : x), true);
                d.dismiss();
            } catch (RuntimeException ex) {
                in.setError(ex instanceof NumberFormatException ? getString(R.string.a_number) : ex.getMessage());
            }
        });
    }

    EditText field(LinearLayout parent, String label, String value, int type) {
        TextView l = text(14, Look.MUTED);
        l.setText(label);
        parent.addView(l);
        EditText t = new EditText(this);
        t.setText(value);
        t.setInputType(type);
        t.setTextColor(Look.INK);
        t.setTypeface(Look.strong);
        t.setMinHeight(dp(48));
        t.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Look.MUTED));
        t.setContentDescription(label);
        parent.addView(t);
        return t;
    }

    void trySet(String key, String value) {
        try { e.applySetting(key, value, true); } catch (RuntimeException ex) { e.setStatus(ex.getMessage()); }
    }

    // --- commands ----------------------------------------------------------------------

    private void onButton(String id) {
        switch (id) {
            case "monitor":
                if (e.monitor.active()) { e.stopMonitoring(); break; }
                askNotifications();
                askBattery(true);
                e.startMonitoring();
                break;
            case "record":
                boolean stopping = e.recorder.running();
                sound(stopping ? android.media.MediaActionSound.STOP_VIDEO_RECORDING : android.media.MediaActionSound.START_VIDEO_RECORDING);
                new Thread(() -> {
                    try {
                        if (stopping) {
                            long secs = (System.currentTimeMillis() - e.recorder.startMs) / 1000;
                            e.stopRecording();
                            toast(e.status.startsWith("video saved")
                                    ? tr(R.string.toast_video_saved, secs / 60, secs % 60, e.recorder.codecName) : e.status);
                        } else {
                            e.startRecording();
                            toast(tr(R.string.toast_recording, e.recorder.codecName));
                        }
                    } catch (Exception ex) { e.setStatus("video failed: " + ex.getMessage()); toast(tr(R.string.toast_video_failed, ex.getMessage())); }
                }).start();
                break;
            case "photo":
                sound(android.media.MediaActionSound.SHUTTER_CLICK);
                if (live != null) live.flash();
                new Thread(() -> {
                    try {
                        e.setStatus("saved " + e.savePhoto());
                        toast(tr(R.string.toast_photo_saved));
                        ui.post(() -> { if (live != null && e.lastPhoto != null) live.offerShare(); });
                    }
                    catch (Exception ex) { e.setStatus("photo failed: " + ex.getMessage()); toast(tr(R.string.toast_photo_failed, ex.getMessage())); }
                }).start();
                break;
            default: safeRun(id, null);
        }
    }

    /** As safeRun, for the capture buttons: a refusal must be seen, the status line is in the Info tab. */
    private void command(String name, String v) {
        try { e.run(name, v); } catch (Exception ex) { toast(ex.getMessage()); }
    }

    private void sharePhoto() {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, e.lastPhoto).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null));
    }

    /** The volume keys take the photo, as in camera apps: works with gloves and at arm's length. */
    @Override public boolean onKeyDown(int code, android.view.KeyEvent ev) {
        if (!shutterKey(code)) return super.onKeyDown(code, ev);
        if (ev.getRepeatCount() == 0) onButton("photo");
        return true;
    }

    @Override public boolean onKeyUp(int code, android.view.KeyEvent ev) { return shutterKey(code) || super.onKeyUp(code, ev); }

    private static boolean shutterKey(int code) {
        return code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || code == android.view.KeyEvent.KEYCODE_VOLUME_UP
                || code == android.view.KeyEvent.KEYCODE_CAMERA;
    }

    private android.media.MediaActionSound shutter;

    /** The system camera sounds (shutter, start and stop recording). */
    private void sound(int which) {
        if (shutter == null) { shutter = new android.media.MediaActionSound(); shutter.load(android.media.MediaActionSound.SHUTTER_CLICK); }
        shutter.play(which);
    }

    void toast(String text) {
        // called from worker threads that can outlive the activity: no activity reference in the toast
        android.content.Context app = getApplicationContext();
        ui.post(() -> android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_SHORT).show());
    }

    /**
     * Streaming with the screen off and monitoring need the phone's battery saver to leave the app running.
     * Asked once at first launch, and again when one of those is switched on without the exemption.
     */
    void askBattery(boolean force) {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null || isFinishing() || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        if (batteryDialog != null && batteryDialog.isShowing()) return;
        android.content.SharedPreferences p = getSharedPreferences("settings", MODE_PRIVATE);
        if (!force && p.getBoolean("batteryAsked", false)) return;
        p.edit().putBoolean("batteryAsked", true).apply();
        batteryDialog = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tr(R.string.battery_title))
                .setMessage(tr(R.string.battery_message))
                .setPositiveButton(tr(R.string.battery_allow), (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                android.net.Uri.parse("package:" + getPackageName())));
                    } catch (RuntimeException ex) { openAppSettings(); }
                })
                .setNeutralButton(tr(R.string.battery_app_settings), (d, w) -> openAppSettings())
                .setNegativeButton(tr(R.string.battery_not_now), null)
                .show();
    }

    void openAppSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ex) { e.setStatus("cannot open the app settings: " + ex.getMessage()); }
    }

    void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
    }

    /** Taps and drags on the displayed image, in displayed-image pixels. */
    private void onImageTap(int x0, int y0, int x1, int y1, boolean drag) {
        if (!areaMode) { safeRun("spot", x1 + "," + y1); picked = true; }
        else if (!drag) safeRun("region", x1 + "," + y1 + ",1,1");
        else safeRun("region", Math.min(x0, x1) + "," + Math.min(y0, y1) + "," + (Math.abs(x0 - x1) + 1) + "," + (Math.abs(y0 - y1) + 1));
    }

    /** Fallback (no ES 3): map through the fitted bitmap of the ImageView. */
    private boolean onImageTouch(View v, MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = ev.getX(); downY = ev.getY(); return true; }
        if (ev.getActionMasked() != MotionEvent.ACTION_UP) return true;
        v.performClick();
        Drawable d = ((ImageView) v).getDrawable();
        if (d == null || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) return true;
        float vw = v.getWidth(), vh = v.getHeight(), sc = Math.min(vw / d.getIntrinsicWidth(), vh / d.getIntrinsicHeight());
        float x0 = (vw - d.getIntrinsicWidth() * sc) / 2, y0 = (vh - d.getIntrinsicHeight() * sc) / 2, k = sc * d.getIntrinsicWidth() / th.outW();
        int ow = th.outW(), oh = th.outH();
        int ax = clamp((downX - x0) / k, ow), ay = clamp((downY - y0) / k, oh), bx = clamp((ev.getX() - x0) / k, ow), by = clamp((ev.getY() - y0) / k, oh);
        onImageTap(ax, ay, bx, by, Math.hypot(ev.getX() - downX, ev.getY() - downY) > dp(12));
        return true;
    }

    private static int clamp(float v, int n) { return Math.max(0, Math.min(n - 1, (int) v)); }

    // --- refresh -------------------------------------------------------------------------

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            ui.removeCallbacks(this);
            update();
            ui.postDelayed(this, 100);
        }
    };

    private void update() {
        if (image != null) {   // fallback path renders the composite on the CPU
            if (visible) th.want();
            image.setImageBitmap(th.notice() == 0 ? th.bitmap : null);   // never a stale picture
        }
        int m = mode();
        if (m != shownMode || relief != shownRelief) {
            shownMode = m;
            shownRelief = relief;
            buildPanel(m);
            for (int i = 0; i < 4; i++) chosen(modes[i], i == m, 0, dp(22));
        }
        show.run();

        // a running session keeps its panel in reach while the camera comes back: the notice is on the image then
        int wait = th.notice();
        boolean past = e.monitor.rows() > 0, cover = wait != 0 && !e.monitor.active() && !e.recorder.running() && !(monitorTab && past);
        if (cover != (connect.getVisibility() == View.VISIBLE)) {   // nothing underneath takes the focus or is read aloud
            show(connect, cover);
            ((android.view.ViewGroup) content).setDescendantFocusability(cover ? android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS : android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
            content.setImportantForAccessibility(cover ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        if (clearAreas != null) show(clearAreas, wait == 0 && !th.regions.isEmpty());
        if (wait != 0) {
            boolean warm = wait == R.string.warming_up, none = "disconnected".equals(th.phase);
            set(connectTitle, tr(warm ? R.string.warm_title : none ? R.string.connect_title : R.string.notice_connecting));
            // anything but the plain "no camera" is worth reading: a refused permission, a camera that does not open
            String why = e.status;
            boolean plain = why.equals(getString(R.string.st_plug_in)) || why.equals(getString(R.string.st_unplugged)) || why.equals(getString(R.string.st_usb_wait)) || why.isEmpty();
            set(connectText, warm ? tr(R.string.warm_text) : !plain && none ? why.substring(0, 1).toUpperCase(Locale.getDefault()) + why.substring(1)
                    : tr(none ? R.string.connect_text : R.string.connecting_text));
            show(history, past);
            float glow = warm ? 0.82f + 0.18f * (float) Math.sin(System.currentTimeMillis() / 600.0) : 0;
            hotLens.setAlpha(hotLens.getAlpha() + (glow - hotLens.getAlpha()) * 0.2f);
        }

        if (live != null) {
            live.showClearAreas(!th.regions.isEmpty() && !relief);
            live.areaMode = areaMode;
            if (relief && !live.isRelief() && !live.canRelief()) relief = false;   // this GPU refused it
            float glass = Float.NaN;
            if (m == BUILDING) glass = th.moldC;
            else if (m == ELECTRICAL) glass = th.elecVsAmbient ? th.airC : th.regionStats.length > 0 ? th.regionStats[0][1] : Float.NaN;
            else if (m == MEASURE || th.alarmOn) glass = th.alarmC;
            // far outside the picture a sheet would only float in the void
            float span = Math.max(th.viewHi - th.viewLo, 0.5f), h = (glass - th.viewLo) / span;
            live.glass(h > 1.25f || h < -0.15f ? Float.NaN : glass, m == ELECTRICAL);
            chosen(flatBtn, !relief, 0, dp(22));
            chosen(reliefBtn, relief, 0, dp(22));
        }
        show(ruler, on());
        if (on()) {
            float[][] rs = th.regionStats;
            float[] marks;
            if (m == ELECTRICAL) { marks = new float[rs.length]; for (int i = 0; i < rs.length; i++) marks[i] = rs[i][1]; }
            else marks = new float[]{m == BUILDING ? th.min : m == MONITOR ? th.max : th.spot};
            ruler.update(marks, relief && m == MEASURE ? th.alarmC : Float.NaN);
        }

        set(notice, !on() ? "" : th.over ? tr(R.string.alarm_above, th.fmt(th.alarmC))
                : th.alarm ? tr(R.string.alarm_rising, th.delta(th.rate))
                : th.frozen ? tr(R.string.frozen_hint)
                : areaMode ? tr(R.string.areas_hint) : "");
        show(notice, notice.getText().length() > 0);

        chosen(areasBtn, areaMode, 0, dp(16));
        chosen(holdBtn, th.frozen, 0, dp(16));
        boolean rec = e.recorder.running();
        long secs = (System.currentTimeMillis() - e.recorder.startMs) / 1000;
        set(recBtn, rec ? String.format(Locale.US, "%d:%02d", secs / 60, secs % 60) : tr(R.string.btn_video));
        recBtn.setTextColor(rec ? Look.REC : Look.INK);
        String recDesc = tr(rec ? R.string.stop_recording : R.string.record_video);
        if (!recDesc.contentEquals(String.valueOf(recBtn.getContentDescription()))) recBtn.setContentDescription(recDesc);
    }

    // --- image sheet and settings ----------------------------------------------------------

    /** Palettes shown on the image being framed, range, contrast, noise and orientation. */
    private void showImageSheet() {
        if (imageSheet != null) imageSheet.dismiss();
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        LinearLayout box = column();
        box.setPadding(dp(18), dp(10), dp(18), dp(16));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(22, Look.INK);
        t.setTypeface(Look.strong);
        t.setText(R.string.btn_image);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView done = button(tr(R.string.set_done), v -> d.dismiss());
        done.setPadding(dp(18), 0, dp(18), 0);
        chosen(done, true, 0, dp(22));
        head.addView(done, new LinearLayout.LayoutParams(-2, dp(44)));
        box.addView(head);

        String[] names = getResources().getStringArray(R.array.palettes);
        ImageView[] thumbs = new ImageView[names.length];
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int c = 0; c < 4; c++) {
                int n = r * 4 + c;
                LinearLayout cell = column();
                cell.setFocusable(true);
                cell.setContentDescription(names[n]);
                cell.setOnClickListener(v -> safeRun("palette", Thermal.PALETTES[n]));
                thumbs[n] = new ImageView(this);
                thumbs[n].setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumbs[n].setBackground(Look.shape(Look.RAISED, dp(12)));
                thumbs[n].setClipToOutline(true);
                cell.setPadding(dp(4), 0, dp(4), 0);
                cell.addView(thumbs[n], new LinearLayout.LayoutParams(-1, dp(66)));
                TextView l = text(13, Look.INK);
                l.setText(names[n]);
                oneLine(l, 13);
                l.setGravity(Gravity.CENTER);
                cell.addView(l, new LinearLayout.LayoutParams(-1, dp(24)));
                row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            box.addView(row, lp);
        }
        TextView grey = text(13, Look.MUTED);
        grey.setText(R.string.img_grey);
        box.addView(grey);

        TextView[] gain = choice(box, R.string.img_range, new String[]{tr(R.string.img_up_to, th.fahrenheit ? "302 °F" : "150 °C"), th.fahrenheit ? "1022 °F" : "550 °C"}, i -> command("gain", i == 0 ? "1" : "0"));
        TextView[] eq = choice(box, R.string.btn_contrast, new String[]{tr(R.string.contrast_detail), tr(R.string.contrast_linear)}, i -> trySet("equalize", i == 0 ? "1" : "0"));
        TextView[] noise = choice(box, R.string.img_noise, new String[]{"0", "1", "2", "3"}, i -> safeRun("denoise", String.valueOf(i)));
        LinearLayout acts = new LinearLayout(this);
        TextView[] three = {tool(R.string.btn_rotate90, R.drawable.ic_rotate, v -> safeRun("rotate", null)), tool(R.string.btn_mirror, R.drawable.ic_mirror, v -> safeRun("mirror", null)),
                tool(R.string.img_calibrate, R.drawable.ic_calibrate, v -> safeRun("ffc", null))};
        for (int i = 0; i < 3; i++) {
            three[i].setBackground(Look.touch(Look.RAISED, dp(14)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1);
            if (i > 0) lp.leftMargin = dp(8);
            acts.addView(three[i], lp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        box.addView(acts, lp);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        android.graphics.drawable.GradientDrawable bg = Look.shape(Look.PANEL, 0);
        float r = dp(24);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sv.setBackground(bg);
        d.setContentView(sv);
        android.view.Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);   // the image above it shows the effect
        w.setGravity(Gravity.BOTTOM | Gravity.END);
        w.setLayout(landscape ? dp(400) : -1, -2);
        Runnable live = new Runnable() {
            long drawn;
            int marked = -1;
            @Override public void run() {
                if (!d.isShowing()) return;
                if (marked != th.palette) for (int i = 0; i < thumbs.length; i++) thumbs[i].setForeground(ring(i == (marked = th.palette)));
                show(grey, th.buildingOn);
                pick(gain, e.gain == 1 ? 0 : e.gain == 0 ? 1 : -1); pick(eq, th.equalize ? 0 : 1); pick(noise, th.denoise);
                if (th.published != drawn && System.currentTimeMillis() % 1000 < 210 || drawn == 0) { drawn = th.published; thumbnails(thumbs); }
                ui.postDelayed(this, 200);
            }
        };
        imageSheet = d;
        d.show();
        live.run();
    }

    private Drawable ring(boolean on) {
        android.graphics.drawable.GradientDrawable g = Look.shape(0, dp(12));
        if (on) g.setStroke(dp(3), Look.INK);
        return g;
    }

    /** The current image in every palette, small. */
    private void thumbnails(ImageView[] to) {
        int w = th.outW() / 3, h = th.outH() / 3;
        int[] index = new int[w * h], px = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int[] s = th.toSensor(x * 3 + 1.5f, y * 3 + 1.5f);
                index[y * w + x] = Math.max(0, Math.min(255, (int) th.index(th.view[s[1] * Thermal.W + s[0]])));
            }
        for (int i = 0; i < to.length; i++) {
            int[] lut = Thermal.lut(i);
            for (int k = 0; k < px.length; k++) px[k] = lut[index[k]];
            to[i].setImageBitmap(android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888));
        }
    }

    private void pick(TextView[] of, int n) { for (int i = 0; i < of.length; i++) chosen(of[i], i == n, 0, dp(22)); }

    /** A label with a few alternatives beside it. */
    TextView[] choice(LinearLayout to, int label, String[] names, java.util.function.IntConsumer pick) {
        LinearLayout row = new LinearLayout(this), set = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = text(15, Look.INK);
        l.setText(label);
        row.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
        set.setBackground(Look.shape(Look.RAISED, dp(22)));
        TextView[] b = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            int n = i;
            b[i] = button(names[i], v -> pick.accept(n));
            b[i].setContentDescription(tr(label) + ", " + names[i]);
            b[i].setMinWidth(dp(44));
            b[i].setPadding(dp(13), 0, dp(13), 0);
            set.addView(b[i], new LinearLayout.LayoutParams(-2, dp(44)));
        }
        row.addView(set);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        to.addView(row, lp);
        return b;
    }

    private void showSettings(int page) {
        if (settings != null) settings.dismiss();   // one at a time
        settings = new SettingsScreen(this).open(page);
    }

    /** From the settings screen when it closes: everything applies even when closed with Back. */
    void settingsClosed() {
        applyWindowFlags();
        if (th.alarmOn || th.rateAlarm > 0) askNotifications();   // the background alarm is a notification
    }
}
