package app.emberglass;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

/** The phone UI. All state lives in {@link Engine}, which outlives this activity while monitoring. */
public class MainActivity extends Activity {
    // Arcade theme (same tokens as the web page, converted from OKLCH)
    static final int PAPER = 0xff0f0415, PAPER_2 = 0xff190d20, SCREEN = 0xff000001, INK = 0xfff2ecf5,
            MUTED = 0xffa79dac, RULE = 0xff41304b, EMBER = 0xfff85200, ACID = 0xffd5e51b;
    /** Trend series colors: validated categorical palette (dataviz reference, dark), fixed order. */
    static final int[] SERIES = {0xffd95926, 0xff3987e5, 0xff199e70, 0xffc98500, 0xffd55181, 0xff0ca30c, 0xff9085e9, 0xffe66767};

    private Engine e;
    private Thermal th;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Typeface display, figures;
    private ThermalView live;          // GPU view (OpenGL ES 3)
    private ImageView image;           // fallback for phones without ES 3: CPU composite
    private TextView stats, maxView, minView, spotView, centerView, panelText;
    private Button recBtn, monitorBtn, areasBtn, freezeBtn, paletteBtn, highBtn, lowBtn, contrastBtn, buildingBtn, elecBtn, refBtn;
    private Stepper airS, rhS, outS, loadS;
    private TrendView trend;
    private long trendKey = -1;   // what the trend chart last showed; redrawn only when it changes
    private LinearLayout panel;
    private final Button[] tabs = new Button[4];
    private int tab = -1;               // open tab, -1 = panel closed (largest image)
    private boolean landscape, areaMode, visible, started;
    private static boolean gpuBroken;   // the shader failed on this phone: use the CPU view
    private android.app.Dialog settingsDialog, batteryDialog;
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

    /** UI actions for end-to-end tests over the debug channel: tab:N, settings, back, areas, recreate. */
    private String debugUi(String action) throws Exception {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        String[] out = {"ok"};
        ui.post(() -> {
            try {
                if (action.startsWith("tab:")) openTab(Integer.parseInt(action.substring(4)));
                else if (action.equals("settings")) showSettings();
                else if (action.equals("areas")) areaMode = !areaMode;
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
        if (settingsDialog != null) settingsDialog.dismiss();
        if (batteryDialog != null) batteryDialog.dismiss();
        settingsDialog = batteryDialog = null;
        if (shutter != null) { shutter.release(); shutter = null; }
        if (Debug.activity == this) { Debug.activity = null; Debug.ui = null; }
        // leaving the app stops everything, unless a monitoring session is running
        if (isFinishing() && !e.monitor.active() && !e.backgroundStream) e.shutdown();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        buildUi();   // camera, server and settings live in the engine; only the views are rebuilt
    }

    private void applyWindowFlags() {
        if (e.keepScreenOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** A UI string in the system language; numbers keep the dot decimal of the readings (Locale.US). */
    private String tr(int id, Object... args) {
        return args.length == 0 ? getString(id) : String.format(Locale.US, getString(id), args);
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void safeRun(String name, String v) {
        try { e.run(name, v); } catch (Exception ex) { e.setStatus(ex.getMessage()); }
    }

    // --- layout ------------------------------------------------------------------------

    private boolean gles3() {
        if (gpuBroken) return false;
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        return am.getDeviceConfigurationInfo().reqGlEsVersion >= 0x30000;
    }

    private void buildUi() {
        if (display == null) {
            display = Typeface.createFromAsset(getAssets(), "fonts/bungee.ttf");
            figures = Typeface.createFromAsset(getAssets(), "fonts/silkscreen.ttf");
        }
        landscape = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        th.displayRot = getWindowManager().getDefaultDisplay().getRotation();   // each orientation keeps its own image rotation
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        if (Build.VERSION.SDK_INT >= 28) {   // landscape viewfinder uses the notch area too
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

        // the image: GPU when available
        View viewer;
        if (gles3()) {
            live = new ThermalView(this, th, SCREEN);
            live.tap = this::onImageTap;
            live.setActive(started);
            live.footer(false);   // the screen shows max/min in the readings; the footer is for exported photos and video
            live.chips(() -> safeRun("region", "clear"), this::sharePhoto, landscape);
            live.onGpuFail = () -> { gpuBroken = true; if (!isDestroyed()) buildUi(); };
            image = null;
            viewer = live;
        } else {
            live = null;
            image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setBackgroundColor(SCREEN);
            image.setOnTouchListener(this::onImageTouch);
            image.setContentDescription(tr(R.string.desc_thermal));
            viewer = image;
        }

        // readings, always visible
        LinearLayout score = new LinearLayout(this);
        score.setPadding(dp(4), dp(6), 0, dp(2));
        maxView = cell(score, tr(R.string.lbl_max), EMBER);
        minView = cell(score, tr(R.string.lbl_min), ACID);
        spotView = cell(score, tr(R.string.lbl_spot), INK);
        centerView = cell(score, tr(R.string.lbl_center), INK);
        stats = text(13, ACID);

        // tabs
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setBaselineAligned(false);
        String[] names = {tr(R.string.tab_measure), tr(R.string.tab_pro), tr(R.string.tab_monitor), tr(R.string.tab_info)};
        for (int i = 0; i < 4; i++) {
            final int n = i;
            Button t = new Button(this);
            t.setText(names[i]);
            t.setAllCaps(false);
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setStateListAnimator(null);
            t.setMinHeight(dp(48));
            t.setPadding(dp(4), 0, dp(4), 0);
            oneLine(t, 14);
            t.setOnClickListener(v -> openTab(tab == n ? -1 : n));   // tap the open tab to close the panel
            tabs[i] = t;
            tabBar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        }
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));
        ScrollView panelScroll = new ScrollView(this);
        panelScroll.addView(panel);

        if (landscape) { viewerView = null; buildCameraLayout(viewer, score, tabBar, panelScroll); return; }

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(PAPER);
        controls.setPadding(dp(8), 0, dp(8), 0);
        controls.addView(score);
        controls.addView(stats);
        LinearLayout capture = new LinearLayout(this);
        capture.setBaselineAligned(false);
        Button photo = button(tr(R.string.btn_photo), false, v -> onButton("photo"));
        recBtn = button(tr(R.string.btn_rec), true, v -> onButton("record"));
        freezeBtn = button(tr(R.string.btn_freeze), false, v -> command("freeze", null));
        Button settings = button(tr(R.string.btn_settings), false, v -> showSettings());
        for (Button b : new Button[]{photo, recBtn, freezeBtn, settings}) capture.addView(b, weight());
        controls.addView(capture);
        controls.addView(tabBar);

        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(PAPER);
        root.setOrientation(LinearLayout.VERTICAL);
        // the viewer is exactly as tall as the image (no black bands); the room left goes to big readings
        viewerView = viewer;
        root.addView(viewer, new LinearLayout.LayoutParams(-1, viewerHeight()));
        bigReadings(score);
        controls.removeView(score);
        root.addView(score, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(controls);
        panelScroll.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        root.addView(panelScroll);
        setContentView(root);
        sheet = null;
        panelHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.34f);
        this.panelScroll = panelScroll;
        openTab(tab);
    }

    private View sheet;   // landscape: the translucent side sheet with the tabs
    private View viewerView;
    private int viewerAspect;   // outW * 1000 + outH the viewer was sized for

    /** Portrait: image height at full width, capped so the controls always fit. */
    private int viewerHeight() {
        int w = getResources().getDisplayMetrics().widthPixels, h = getResources().getDisplayMetrics().heightPixels;
        viewerAspect = th.outW() * 1000 + th.outH();
        return Math.min(w * th.outH() / th.outW(), (int) (h * 0.58f));
    }

    /** Portrait readings as a 2x2 grid of large figures filling the space under the image. */
    private void bigReadings(LinearLayout score) {
        java.util.List<View> cells = new java.util.ArrayList<>();
        for (int i = 0; i < score.getChildCount(); i++) cells.add(score.getChildAt(i));
        score.removeAllViews();
        score.setOrientation(LinearLayout.VERTICAL);
        score.setPadding(dp(16), dp(4), dp(16), dp(4));
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int c = 0; c < 2; c++) {
                LinearLayout cell = (LinearLayout) cells.get(r * 2 + c);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(android.view.Gravity.CENTER_VERTICAL);
                ((TextView) cell.getChildAt(0)).setTextSize(13);
                ((TextView) cell.getChildAt(1)).setTextSize(30);
                row.addView(cell, new LinearLayout.LayoutParams(0, -1, 1));
            }
            score.addView(row, new LinearLayout.LayoutParams(-1, 0, 1));
        }
    }

    /**
     * Landscape is a camera: the image fills the screen, the controls float over it. A column of round
     * buttons on the right (settings, freeze, shutter, record), the readings top left, and the
     * tabs in a translucent sheet that slides over the image only when asked for.
     */
    private void buildCameraLayout(View viewer, LinearLayout score, LinearLayout tabBar, ScrollView panelScroll) {
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(0xff000000);
        root.addView(viewer, new android.widget.FrameLayout.LayoutParams(-1, -1));

        int col = dp(124);
        // readings, big, stacked down the left band the 4:3 image leaves free: nothing covers the picture
        score.setOrientation(LinearLayout.VERTICAL);
        float dens = getResources().getDisplayMetrics().density;
        int screenW = getResources().getDisplayMetrics().widthPixels, screenH = getResources().getDisplayMetrics().heightPixels;
        int band = Math.max(dp(110), (screenW - col - screenH * 4 / 3) / 2 - dp(8));   // free width left of a 4:3 image
        for (int i = 0; i < score.getChildCount(); i++) {
            LinearLayout c = (LinearLayout) score.getChildAt(i);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(android.view.Gravity.CENTER_VERTICAL);
            c.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));   // four equal rows over the full height
            TextView label = (TextView) c.getChildAt(0), value = (TextView) c.getChildAt(1);
            label.setTextSize(13);
            value.setTextSize(Math.min(34, band / dens / 4.2f));   // as large as the band allows for "123.4"
        }
        score.setPadding(dp(14), dp(16), dp(8), dp(16));
        android.widget.FrameLayout.LayoutParams sp = new android.widget.FrameLayout.LayoutParams(band, -1, android.view.Gravity.START);
        root.addView(score, sp);
        stats.setBackground(glass(dp(10)));
        stats.setPadding(dp(12), dp(4), dp(12), dp(4));
        android.widget.FrameLayout.LayoutParams tp = new android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM | android.view.Gravity.START);
        tp.setMargins(dp(12), 0, 0, dp(12));
        root.addView(stats, tp);

        // the button column
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        column.setBackgroundColor(PAPER);
        column.setPadding(0, dp(12), 0, dp(12));
        // Arcade press surfaces with text labels (no symbol icons); Photo is the one filled control
        Button settings = button(tr(R.string.btn_settings), false, v -> showSettings());
        freezeBtn = button(tr(R.string.btn_freeze), false, v -> command("freeze", null));
        Button shutter = button(tr(R.string.btn_photo), true, v -> onButton("photo"));
        recBtn = button(tr(R.string.btn_rec), false, v -> onButton("record"));
        View[] order = {settings, freezeBtn, shutter, recBtn};
        for (int i = 0; i < order.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(order[i] == shutter ? 64 : 52));
            lp.setMargins(dp(10), 0, dp(6), 0);
            column.addView(order[i], lp);
            if (i < order.length - 1) column.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));   // even spacing
        }
        root.addView(column, new android.widget.FrameLayout.LayoutParams(col, -1, android.view.Gravity.END));

        // the side sheet: the open tab's panel, faded over the image
        LinearLayout sh = new LinearLayout(this);
        sh.setOrientation(LinearLayout.VERTICAL);
        sh.setBackgroundColor(0xb30f0415);   // faded: the image stays visible behind the panel
        sh.addView(panelScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        android.widget.FrameLayout.LayoutParams shp = new android.widget.FrameLayout.LayoutParams(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.42f), -1, android.view.Gravity.END);
        shp.rightMargin = col;
        shp.bottomMargin = dp(64);   // above the mode strip
        root.addView(sh, shp);
        // the tabs as a camera mode strip at the bottom of the image: tap to open, tap again to close
        tabBar.setBackground(glass(dp(24)));
        tabBar.setPadding(dp(6), 0, dp(6), 0);
        for (Button t : tabs) {
            t.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(44)));
            t.setPadding(dp(16), 0, dp(16), 0);
            t.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);   // as wide as its text here
            t.setTextSize(14);
            t.setMinWidth(0);
        }
        android.widget.FrameLayout.LayoutParams tbp = new android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        tbp.bottomMargin = dp(10);
        tbp.rightMargin = col;
        root.addView(tabBar, tbp);
        sheet = sh;
        // the image may run under a notch or a camera hole, readings and buttons may not
        if (Build.VERSION.SDK_INT >= 28) root.setOnApplyWindowInsetsListener((v, in) -> {
            android.view.DisplayCutout cut = in.getDisplayCutout();
            int l = cut == null ? 0 : cut.getSafeInsetLeft(), r = cut == null ? 0 : cut.getSafeInsetRight();
            score.setPadding(dp(14) + l, dp(16), dp(8), dp(16));
            sp.width = band + l;
            tp.leftMargin = dp(12) + l;
            column.setPadding(0, dp(12), r, dp(12));
            column.getLayoutParams().width = col + r;
            shp.rightMargin = tbp.rightMargin = col + r;
            v.requestLayout();
            return in;
        });
        setContentView(root);
        this.panelScroll = panelScroll;
        openTab(tab);
    }

    /** Dark translucent rounded backing for text over the image. */
    private Drawable glass(int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xa6000000);
        g.setCornerRadius(radius);
        return g;
    }

    /** Round camera button; the shutter is a white ring around an ember disc. */
    private Button round(String label, int sizeDp, boolean shutter, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(shutter ? 0 : 18);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(INK);
        b.setStateListAnimator(null);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinHeight(0);
        GradientDrawable face = new GradientDrawable();
        face.setShape(GradientDrawable.OVAL);
        face.setColor(shutter ? EMBER : 0x80000000);
        face.setStroke(dp(shutter ? 5 : 2), shutter ? 0xffffffff : INK);
        GradientDrawable down = new GradientDrawable();
        down.setShape(GradientDrawable.OVAL);
        down.setColor(shutter ? 0xffffffff : 0xcc000000);
        down.setStroke(dp(shutter ? 5 : 2), ACID);
        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, down);
        st.addState(new int[]{}, face);
        b.setBackground(st);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        b.setOnClickListener(l);
        b.setContentDescription(shutter ? tr(R.string.btn_photo) : label);
        return b;
    }

    private ScrollView panelScroll;
    private int panelHeight;

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.rightMargin = dp(8);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(4);
        return lp;
    }

    /** Small screens, large system fonts and long words shrink the label instead of cutting it. */
    private void oneLine(TextView t, int sp) {
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(dp(8), Math.max(dp(9), Math.round(sp * getResources().getDisplayMetrics().scaledDensity)),
                1, android.util.TypedValue.COMPLEX_UNIT_PX);
    }

    private Button button(String label, boolean filled, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(filled ? PAPER : INK);
        b.setBackground(press(filled));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(48));
        b.setPadding(dp(3), 0, dp(7), 0);
        oneLine(b, 13);
        b.setOnClickListener(l);
        return b;
    }

    /** Opens a tab in the bottom panel, or closes the panel (-1) to give the image the room. */
    private void openTab(int n) {
        tab = n;
        for (int i = 0; i < 4; i++) {
            boolean on = i == n;
            if (sheet != null) {   // mode strip over the image: the open tab in ember, the others plain
                tabs[i].setTextColor(on ? EMBER : INK);
                tabs[i].setBackgroundColor(0);
            } else {
                tabs[i].setTextColor(on ? PAPER : INK);
                tabs[i].setBackgroundColor(on ? EMBER : PAPER_2);
            }
        }
        panel.removeAllViews();
        paletteBtn = highBtn = lowBtn = contrastBtn = areasBtn = monitorBtn = buildingBtn = elecBtn = refBtn = null;
        airS = rhS = outS = loadS = null;
        trend = null;
        panelText = null;
        if (sheet != null) {   // landscape: a faded sheet that fades in over the image and out again
            View sh = sheet;
            sh.animate().cancel();
            if (n < 0) sh.animate().alpha(0).setDuration(160).withEndAction(() -> sh.setVisibility(View.GONE)).start();
            else {
                if (sh.getVisibility() != View.VISIBLE) { sh.setAlpha(0); sh.setVisibility(View.VISIBLE); }
                sh.animate().alpha(1).setDuration(160).start();
            }
        }
        else panelScroll.getLayoutParams().height = n < 0 ? 0 : panelHeight;
        panelScroll.requestLayout();
        if (n < 0) return;
        switch (n) {
            case 0: {   // measure
                LinearLayout r1 = row(), r2 = row(), r3 = row();
                paletteBtn = button(tr(R.string.btn_palette), false, v -> safeRun("palette", null));
                contrastBtn = button(tr(R.string.btn_contrast), false, v -> trySet("equalize", th.equalize ? "0" : "1"));
                Button ffc = button(tr(R.string.btn_ffc), false, v -> safeRun("ffc", null));
                r1.addView(paletteBtn, weight()); r1.addView(contrastBtn, weight()); r1.addView(ffc, weight());
                highBtn = button("−15…150 °C", false, v -> safeRun("gain", "1"));
                lowBtn = button("50…550 °C", false, v -> safeRun("gain", "0"));
                r2.addView(highBtn, weight()); r2.addView(lowBtn, weight());
                areasBtn = button(tr(R.string.btn_areas), false, v -> areaMode = !areaMode);
                Button clear = button(tr(R.string.btn_clear_areas), false, v -> safeRun("region", "clear"));
                Button mirror = button(tr(R.string.btn_mirror), false, v -> safeRun("mirror", null));
                r3.addView(areasBtn, weight()); r3.addView(clear, weight());
                LinearLayout r4 = row();
                r4.addView(button(tr(R.string.btn_rotate90), false, v -> safeRun("rotate", null)), weight());
                r4.addView(mirror, weight());
                note(tr(R.string.note_range));
                panelText = text(13, INK);
                panel.addView(panelText);
                break;
            }
            case 1: {   // pro
                LinearLayout r = row();
                buildingBtn = button(tr(R.string.btn_building), false, v -> trySet("buildingOn", th.buildingOn ? "0" : "1"));
                elecBtn = button(tr(R.string.btn_electrical), false, v -> trySet("elecOn", th.elecOn ? "0" : "1"));
                r.addView(buildingBtn, weight()); r.addView(elecBtn, weight());
                panelText = text(13, INK);
                panel.addView(panelText);
                airS = new Stepper(tr(R.string.pro_air), "airC", true, 0, -40, 600);
                rhS = new Stepper(tr(R.string.pro_rh), "rh", false, 1, 1, 100);
                outS = new Stepper(tr(R.string.pro_out), "outC", true, 0, -40, 600);
                loadS = new Stepper(tr(R.string.pro_load), "load", false, 5, 10, 100);
                refBtn = button("", false, v -> trySet("elecRef", th.elecVsAmbient ? "area1" : "ambient"));
                row().addView(refBtn, weight());
                note(tr(R.string.note_pro));
                break;
            }
            case 2: {   // monitor
                LinearLayout r = row();
                monitorBtn = button(tr(R.string.btn_start_monitoring), false, v -> onButton("monitor"));
                r.addView(monitorBtn, weight());
                panelText = text(13, INK);
                panel.addView(panelText);
                trend = new TrendView(this);
                trendKey = -1;
                panel.addView(trend, new LinearLayout.LayoutParams(-1, dp(170)));
                break;
            }
            default: {  // info
                panelText = text(13, INK);
                panel.addView(panelText);
            }
        }
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setBaselineAligned(false);   // a shrunk label must not push its button down
        panel.addView(r);
        return r;
    }

    private void note(String t) {
        TextView v = text(12, MUTED);
        v.setText(t);
        panel.addView(v);
    }

    private void selected(Button b, boolean on) {
        if (b == null) return;
        b.setTextColor(on ? PAPER : INK);
        b.setBackground(press(on));
    }

    /** A "label − value +" row for a Pro setting. Temperatures show in the current unit; the engine stores Celsius. */
    private final class Stepper {
        final LinearLayout row = row();
        final TextView value = text(14, INK);
        final String label, key;
        final boolean temp;
        final float step, lo, hi;   // step in %, only for non-temperature values; lo/hi in the engine's unit

        Stepper(String label, String key, boolean temp, float step, float lo, float hi) {
            this.label = label; this.key = key; this.temp = temp; this.step = step; this.lo = lo; this.hi = hi;
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView l = text(14, MUTED);
            l.setText(label);
            row.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(stepButton("−", R.string.desc_less, -1));
            value.setGravity(android.view.Gravity.CENTER);
            value.setMinWidth(dp(72));
            value.setMinHeight(dp(48));
            value.setOnClickListener(v -> edit());
            row.addView(value);
            row.addView(stepButton("+", R.string.desc_more, 1));
        }

        private Button stepButton(String sign, int desc, int dir) {
            Button b = button(sign, false, v -> bump(dir));
            b.setMinWidth(dp(48));
            b.setContentDescription(tr(desc, label));
            return b;
        }

        float current() { return key.equals("airC") ? th.airC : key.equals("rh") ? th.rh : key.equals("outC") ? th.outC : th.loadPct; }
        float shown(float v) { return temp && th.fahrenheit ? v * 9 / 5 + 32 : v; }
        float toEngine(float v) { return temp && th.fahrenheit ? (v - 32) * 5 / 9 : v; }

        void bump(int dir) {
            // step from the rounded displayed value so Fahrenheit steps do not drift through the Celsius store
            float v = Math.round(shown(current()) * 10) / 10f + dir * (temp ? (th.fahrenheit ? 1 : 0.5f) : step);
            trySet(key, String.format(Locale.US, "%.2f", toEngine(Math.max(shown(lo), Math.min(shown(hi), v)))));
        }

        void update(boolean show) {
            row.setVisibility(show ? View.VISIBLE : View.GONE);
            if (!show) return;
            String t = temp ? th.fmt(current()) : String.format(Locale.US, "%.0f%%", current());
            if (!t.contentEquals(value.getText())) value.setText(t);
        }

        void edit() {
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(8), dp(20), dp(8));
            box.setBackgroundColor(PAPER_2);
            EditText in = field(box, label + (temp ? (th.fahrenheit ? " (°F)" : " (°C)") : " (%)"),
                    String.format(Locale.US, temp ? "%.1f" : "%.0f", shown(current())),
                    InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | (temp ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
            android.app.AlertDialog d = new android.app.AlertDialog.Builder(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
                    .setView(box).setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show();
            d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            in.selectAll();
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {   // stays open on a bad value
                try {
                    e.applySetting(key, String.format(Locale.US, "%.2f", toEngine(Float.parseFloat(in.getText().toString()))), true);
                    d.dismiss();
                } catch (RuntimeException ex) {
                    in.setError(ex instanceof NumberFormatException ? getString(R.string.a_number) : ex.getMessage());
                }
            });
        }
    }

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

    private void toast(String text) {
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

    private void openAppSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ex) { e.setStatus("cannot open the app settings: " + ex.getMessage()); }
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
    }

    /** Taps and drags on the displayed image, in displayed-image pixels. */
    private void onImageTap(int x0, int y0, int x1, int y1, boolean drag) {
        if (!areaMode) safeRun("spot", x1 + "," + y1);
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

    private TextView cell(LinearLayout parent, String label, int color) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView l = new TextView(this);
        l.setText(label + " ");
        l.setTextColor(MUTED);
        l.setTextSize(11);
        l.setTypeface(Typeface.DEFAULT_BOLD);
        TextView v = new TextView(this);
        v.setText("--");
        v.setTextColor(color);
        v.setTypeface(figures);
        v.setSingleLine(true);
        v.setTextSize(14);
        c.addView(l);
        c.addView(v);
        parent.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
        return v;
    }

    /** Press surface: square, 2dp ink border, hard acid offset shadow; pressed slams onto the shadow. */
    private Drawable press(boolean filled) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, pressLayers(filled, dp(3)));
        s.addState(new int[]{}, pressLayers(filled, 0));
        return s;
    }

    private Drawable pressLayers(boolean filled, int shift) {
        int off = dp(4);
        GradientDrawable shadow = new GradientDrawable();
        shadow.setColor(ACID);
        shadow.setCornerRadius(dp(4));
        GradientDrawable face = new GradientDrawable();
        face.setColor(filled ? EMBER : PAPER_2);
        face.setStroke(dp(2), INK);
        face.setCornerRadius(dp(4));
        LayerDrawable l = new LayerDrawable(new Drawable[]{shadow, face});
        l.setLayerInset(0, off, off, 0, 0);
        l.setLayerInset(1, shift, shift, off - shift, off - shift);
        return l;
    }

    private TextView text(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(sp);
        t.setPadding(dp(4), dp(4), 0, dp(4));
        return t;
    }

    // --- refresh -------------------------------------------------------------------------

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (image != null) {   // fallback path renders the composite on the CPU
                if (visible) th.want();
                image.setImageBitmap(th.notice() == 0 ? th.bitmap : null);   // never a stale picture
            }
            if (!landscape && viewerView != null && th.outW() * 1000 + th.outH() != viewerAspect) {
                viewerView.getLayoutParams().height = viewerHeight();
                viewerView.requestLayout();
            }
            if (live != null) { live.showClearAreas(!th.regions.isEmpty()); live.areaMode = areaMode; }
            boolean on = th.frames > 0 && !th.warming;
            stats.setText(!on ? (e.cam != null || e.replaying ? tr(R.string.warming_up) : e.status)
                    : th.over ? tr(R.string.alarm_above, th.fmt(th.alarmC))
                    : th.alarm ? tr(R.string.alarm_rising, th.delta(th.rate))
                    : th.frozen ? tr(R.string.frozen_hint)
                    : areaMode ? tr(R.string.areas_hint) : "");
            stats.setVisibility(stats.getText().length() == 0 ? View.GONE : View.VISIBLE);
            maxView.setText(on ? th.num(th.max) : "--");
            minView.setText(on ? th.num(th.min) : "--");
            spotView.setText(on ? th.num(th.spot) : "--");
            centerView.setText(on ? th.num(th.center) : "--");
            boolean rec = e.recorder.running();
            String recDesc = rec ? tr(R.string.stop_recording) : tr(R.string.record_video);
            if (!recDesc.contentEquals(String.valueOf(recBtn.getContentDescription()))) recBtn.setContentDescription(recDesc);
            recBtn.setText(rec ? String.format(Locale.US, (System.currentTimeMillis() / 500) % 2 == 0 ? "● %d:%02d" : "○ %d:%02d", (System.currentTimeMillis() - e.recorder.startMs) / 60000,
                    (System.currentTimeMillis() - e.recorder.startMs) / 1000 % 60) : tr(R.string.btn_rec));
            if (paletteBtn != null) paletteBtn.setText(Thermal.PALETTES[th.palette]);
            if (contrastBtn != null) contrastBtn.setText(th.equalize ? tr(R.string.contrast_detail) : tr(R.string.contrast_linear));
            selected(highBtn, e.gain == 1);
            selected(lowBtn, e.gain == 0);
            selected(areasBtn, areaMode);
            selected(freezeBtn, th.frozen);
            selected(buildingBtn, th.buildingOn);
            selected(elecBtn, th.elecOn);
            if (airS != null) {
                airS.update(th.buildingOn || th.elecOn && th.elecVsAmbient);
                rhS.update(th.buildingOn);
                outS.update(th.buildingOn);
                loadS.update(th.elecOn);
                refBtn.setVisibility(th.elecOn ? View.VISIBLE : View.GONE);
                String ref = tr(th.elecVsAmbient ? R.string.set_ref_ambient : R.string.set_ref_area1);
                if (!ref.contentEquals(refBtn.getText())) refBtn.setText(ref);
            }
            if (monitorBtn != null) monitorBtn.setText(e.monitor.active() ? tr(R.string.btn_stop_monitoring) : tr(R.string.btn_start_monitoring));
            if (panelText != null) panelText.setText(panelInfo(on));
            if (trend != null) {   // samples arrive every intervalSec, not at the 10 Hz refresh
                long tk = e.monitor.rows() * 64L + th.regionStats.length * 4 + (th.fahrenheit ? 2 : 0) + (e.monitor.active() ? 1 : 0);
                if (tk != trendKey) { trendKey = tk; trend.invalidate(); }
            }
            ui.postDelayed(this, 100);
        }
    };

    private String panelInfo(boolean on) {
        StringBuilder s = new StringBuilder();
        float[][] rs = th.regionStats;
        if (tab == 0 || tab == 1) {
            for (int i = 0; i < rs.length; i++) {
                s.append(tr(R.string.region_line, i + 1, th.num(rs[i][0]), th.num(rs[i][1]), th.num(rs[i][2])));
                if (!Float.isNaN(rs[i][6])) s.append(tr(R.string.region_rh, rs[i][6]));
                if (th.buildingOn && !Float.isNaN(rs[i][3])) s.append(String.format(Locale.US, "  fRsi %.2f%s", rs[i][3], rs[i][3] < th.fRsiReq ? tr(R.string.risk) : ""));
                if (th.elecOn && rs[i][5] >= 0) {
                    s.append("  ΔT ").append(th.delta(rs[i][4]));
                    if (th.loadPct < 100 && !Float.isNaN(rs[i][7])) s.append(tr(R.string.at_full_load, th.delta(rs[i][7])));
                    s.append(": ").append(getResources().getStringArray(R.array.severity)[(int) rs[i][5]]);
                }
                if (th.elecOn && !th.elecVsAmbient && i == 0) s.append(tr(R.string.reference));
                s.append('\n');
            }
        }
        if (tab == 1) {
            if (th.buildingOn) {
                s.append(tr(R.string.dew_point, th.fmt(th.dewC), th.fmt(th.moldC), th.fmt(th.watchC)));
                if (on) {
                    s.append(tr(th.dewMargin < 0 ? R.string.cold_below : R.string.cold_above, th.fmt(th.min), th.coldRh, th.delta(Math.abs(th.dewMargin))));
                    if (!Float.isNaN(th.spotRh)) s.append(tr(R.string.spot_rh, th.fmt(th.spot), th.spotRh));
                    s.append(th.dewShare > 0 ? tr(R.string.verdict_dew, th.dewShare * 100)
                            : th.moldShare > 0 ? tr(R.string.verdict_mold, th.moldShare * 100)
                            : th.watchShare > 0 ? tr(R.string.verdict_watch, th.watchShare * 100)
                            : tr(R.string.verdict_ok));
                    boolean known = !Float.isNaN(th.fRsiMin) && !Float.isNaN(th.fRsiReq);
                    s.append(tr(R.string.frsi_coldest, dashed(th.fRsiMin), dashed(th.fRsiReq),
                            !known ? "--" : th.fRsiMin < th.fRsiReq ? tr(R.string.mold_risk_caps) : tr(R.string.fine)));
                }
                if (!th.envelopeValid) s.append(tr(R.string.envelope_invalid));
            }
            if (th.elecOn && rs.length == 0) s.append(tr(R.string.elec_no_areas));
            else if (th.elecOn && rs.length == 1 && !th.elecVsAmbient) s.append(tr(R.string.elec_need_second));
            if (!th.buildingOn && !th.elecOn) s.append(tr(R.string.pro_off));
            if (on && th.rateAlarm > 0)
                s.append(tr(R.string.max_rising, th.fahrenheit ? th.rate * 9 / 5 : th.rate, th.fahrenheit ? "F" : "C"));
        }
        if (tab == 2) {
            s.append(e.monitor.active() ? tr(R.string.monitor_active, e.monitor.rows(), e.monitor.intervalSec)
                    : tr(R.string.monitor_idle));
        }
        if (tab == 3) {
            s.append(e.status).append("\nhttp://").append(Engine.ip()).append(':').append(e.port);
            if (!e.serial.isEmpty()) s.append("\nSN ").append(e.serial).append(", ").append(e.firmware);
            s.append(tr(R.string.info_camera, th.camFps, th.fps,
                    live != null ? "GPU" : "CPU " + Thermal.SCALE + "x"));
            if (e.vtemp >= 0) s.append(tr(R.string.sensor_counter, e.vtemp));
        }
        return s.toString().trim();
    }

    private static String dashed(float v) { return Float.isNaN(v) ? "--" : String.format(Locale.US, "%.2f", v); }

    // --- settings dialog -----------------------------------------------------------------

    private void showSettings() {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), dp(8), dp(20), dp(8));
        list.setBackgroundColor(PAPER_2);

        section(list, tr(R.string.set_units));
        RadioGroup units = new RadioGroup(this);
        units.setOrientation(LinearLayout.HORIZONTAL);
        RadioButton c = radio(tr(R.string.set_celsius)), f = radio(tr(R.string.set_fahrenheit));
        units.addView(c);
        units.addView(f);
        (th.fahrenheit ? f : c).setChecked(true);
        list.addView(units);

        section(list, tr(R.string.set_on_image));
        toggle(list, tr(R.string.set_mark_max), "markMax", th.markMax);
        toggle(list, tr(R.string.set_mark_min), "markMin", th.markMin);
        toggle(list, tr(R.string.set_mark_center), "markCenter", th.markCenter);
        toggle(list, tr(R.string.set_mark_spot), "markSpot", th.markSpot);
        toggle(list, tr(R.string.set_scale_bar), "scaleBar", th.scaleBar);
        toggle(list, tr(R.string.set_equalize), "equalize", th.equalize);
        toggle(list, tr(R.string.set_mirror), "mirror", th.mirror);
        Button clear = new Button(this);
        clear.setText(tr(R.string.set_clear_areas));
        clear.setAllCaps(false);
        clear.setOnClickListener(v -> safeRun("region", "clear"));
        list.addView(clear);

        section(list, tr(R.string.set_alarm));
        toggle(list, tr(R.string.set_alarm_on), "alarmOn", th.alarmOn);
        EditText alarmC = temperature(list, tr(R.string.set_threshold), "alarmC", th.alarmC);

        section(list, tr(R.string.set_color_scale));
        toggle(list, tr(R.string.set_range_lock), "rangeLock", th.rangeLock);
        EditText lo = temperature(list, tr(R.string.set_scale_from), "rangeLo", th.rangeLo);
        EditText hi = temperature(list, tr(R.string.set_scale_to), "rangeHi", th.rangeHi);

        section(list, tr(R.string.set_corrections));
        EditText ems = plain(list, tr(R.string.set_emissivity), "emissivity", e.corrEmissivity);
        EditText refl = temperature(list, tr(R.string.set_reflected), "reflectedC", e.corrReflectedC);
        plain(list, tr(R.string.set_distance), "distanceM", e.corrDistanceM);
        TextView ml = text(14, MUTED);
        ml.setText(tr(R.string.set_material));
        list.addView(ml);
        android.widget.Spinner materials = new android.widget.Spinner(this);
        String[] mats = new String[Pro.MATERIALS.length + 1];
        mats[0] = tr(R.string.set_choose_material);
        System.arraycopy(getResources().getStringArray(R.array.materials), 0, mats, 1, Pro.MATERIALS.length);   // same order
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_item, mats);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        materials.setAdapter(ad);
        materials.setMinimumHeight(dp(48));
        list.addView(materials);

        section(list, tr(R.string.set_building));
        toggle(list, tr(R.string.set_building_on), "buildingOn", th.buildingOn);
        EditText air = temperature(list, tr(R.string.set_indoor_air), "airC", th.airC);
        plain(list, tr(R.string.set_humidity), "rh", th.rh);
        EditText out = temperature(list, tr(R.string.set_outdoor_air), "outC", th.outC);
        TextView bh = text(13, MUTED);
        bh.setText(tr(R.string.set_building_help));
        list.addView(bh);

        section(list, tr(R.string.set_electrical));
        toggle(list, tr(R.string.set_elec_on), "elecOn", th.elecOn);
        RadioGroup ref = new RadioGroup(this);
        RadioButton r1 = radio(tr(R.string.set_ref_area1)), r2 = radio(tr(R.string.set_ref_ambient));
        ref.addView(r1);
        ref.addView(r2);
        (th.elecVsAmbient ? r2 : r1).setChecked(true);
        ref.setOnCheckedChangeListener((g, id) -> trySet("elecRef", r2.isChecked() ? "ambient" : "area1"));
        list.addView(ref);
        plain(list, tr(R.string.set_load), "load", th.loadPct);
        plain(list, tr(R.string.set_rate_alarm), "rateAlarm", th.rateAlarm);
        TextView eh = text(13, MUTED);
        eh.setText(tr(R.string.set_elec_help));
        list.addView(eh);

        section(list, tr(R.string.set_monitoring));
        plain(list, tr(R.string.set_log_every), "logInterval", e.monitor.intervalSec);
        plain(list, tr(R.string.set_timelapse), "snapshotMin", e.monitor.snapshotMin);
        TextView where = text(13, MUTED);
        where.setText(tr(R.string.set_monitor_where));
        list.addView(where);

        section(list, tr(R.string.set_web));
        toggle(list, tr(R.string.set_remote), "remoteControl", e.remoteControl);
        EditText pin = field(list, tr(R.string.set_pin), e.webPin, InputType.TYPE_CLASS_NUMBER);

        section(list, tr(R.string.set_phone));
        toggle(list, tr(R.string.set_keep_screen), "keepScreenOn", e.keepScreenOn);
        toggle(list, tr(R.string.set_background), "backgroundStream", e.backgroundStream);
        toggle(list, tr(R.string.set_record_raw), "recordRaw", e.recordRaw);
        Button battery = new Button(this);
        battery.setText(tr(R.string.set_battery));
        battery.setAllCaps(false);
        battery.setOnClickListener(v -> askBattery(true));
        list.addView(battery);

        if (Updater.available(this)) {
            section(list, tr(R.string.set_updates));
            toggle(list, tr(R.string.set_upd_check), Updater.enabled(this), on -> { Updater.setEnabled(this, on); Updater.check(this); });
            toggle(list, tr(R.string.set_upd_beta), Updater.beta(this), on -> { Updater.setBeta(this, on); Updater.check(this); });
        }

        materials.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> a, View v, int pos, long id) {
                if (pos > 0) ems.setText(String.valueOf(Pro.materialEmissivity(Pro.MATERIALS[pos - 1])));
            }
            public void onNothingSelected(android.widget.AdapterView<?> a) { }
        });

        // switching the unit converts the temperature fields in place
        EditText[] temps = {alarmC, lo, hi, refl, air, out};
        units.setOnCheckedChangeListener((g, id) -> {
            boolean toF = f.isChecked();
            if (toF == th.fahrenheit) return;
            trySet("fahrenheit", toF ? "1" : "0");
            for (EditText t : temps) {
                try {
                    float v = Float.parseFloat(t.getText().toString());
                    t.setTag(Boolean.TRUE);   // skip the watcher: the stored Celsius value does not change
                    t.setText(String.format(Locale.US, "%.1f", toF ? v * 9 / 5 + 32 : (v - 32) * 5 / 9));
                    t.setTag(null);
                } catch (NumberFormatException ignored) { }
            }
        });

        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        if (settingsDialog != null) settingsDialog.dismiss();   // one at a time
        settingsDialog = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
                .setView(sv)
                .setPositiveButton(tr(R.string.set_done), null)
                .setOnDismissListener(d -> {   // everything applies even when closed with Back
                    applyWindowFlags();
                    if (th.alarmOn || th.rateAlarm > 0) askNotifications();   // the background alarm is a notification
                    try { if (!pin.getText().toString().equals(e.webPin)) e.applySetting("webPin", pin.getText().toString(), true); }
                    catch (RuntimeException ex) { toast(tr(R.string.pin_kept)); }
                })
                .show();
    }

    private RadioButton radio(String label) {
        RadioButton r = new RadioButton(this);
        r.setText(label);
        r.setTextColor(INK);
        r.setMinHeight(dp(48));
        r.setButtonTintList(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{EMBER, MUTED}));
        r.setPadding(0, 0, dp(16), 0);
        return r;
    }

    private void section(LinearLayout parent, String title) {
        TextView t = text(16, ACID);
        t.setText(title);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(16), 0, dp(4));
        parent.addView(t);
    }

    private void toggle(LinearLayout parent, String label, String key, boolean value) {
        toggle(parent, label, value, c -> {
            trySet(key, c ? "1" : "0");
            if (c && key.equals("backgroundStream")) { askNotifications(); askBattery(true); }   // runs a foreground service
        });
    }

    private void toggle(LinearLayout parent, String label, boolean value, java.util.function.Consumer<Boolean> onChange) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setText(label);
        sw.setTextColor(INK);
        sw.setTextSize(15);
        sw.setChecked(value);
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new android.content.res.ColorStateList(st, new int[]{EMBER, MUTED}));
        sw.setTrackTintList(new android.content.res.ColorStateList(st, new int[]{0x99f85200, RULE}));
        sw.setMinHeight(dp(48));
        sw.setOnCheckedChangeListener((b, c) -> onChange.accept(c));
        parent.addView(sw);
    }

    /** A temperature field shown in the current unit; the engine always stores Celsius. */
    private EditText temperature(LinearLayout parent, String label, String key, float celsius) {
        boolean fUnit = th.fahrenheit;
        EditText t = field(parent, label + (fUnit ? " (°F)" : " (°C)"),
                String.format(Locale.US, "%.1f", fUnit ? celsius * 9 / 5 + 32 : celsius),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        t.addTextChangedListener(new Watcher(t, s -> {
            float v = Float.parseFloat(s);
            float cel = th.fahrenheit ? (v - 32) * 5 / 9 : v;
            e.applySetting(key, String.format(Locale.US, "%.2f", cel), true);
        }));
        return t;
    }

    private EditText plain(LinearLayout parent, String label, String key, float value) {
        EditText t = field(parent, label, value == Math.rint(value) ? String.valueOf((int) value) : String.valueOf(value),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        t.addTextChangedListener(new Watcher(t, s -> e.applySetting(key, s, true)));
        return t;
    }

    private EditText field(LinearLayout parent, String label, String value, int type) {
        TextView l = text(14, MUTED);
        l.setText(label);
        parent.addView(l);
        EditText t = new EditText(this);
        t.setText(value);
        t.setInputType(type);
        t.setTextColor(INK);
        t.setMinHeight(dp(48));
        parent.addView(t);
        return t;
    }

    interface Apply { void apply(String s); }

    /** Applies a field as the user types; shows the engine's range message on bad input. */
    private static final class Watcher implements android.text.TextWatcher {
        final EditText t; final Apply a;
        Watcher(EditText t, Apply a) { this.t = t; this.a = a; }
        public void beforeTextChanged(CharSequence c, int s, int b, int n) { }
        public void onTextChanged(CharSequence c, int s, int b, int n) { }
        public void afterTextChanged(android.text.Editable ed) {
            if (t.getTag() != null) return;
            try { a.apply(ed.toString()); t.setError(null); }
            catch (RuntimeException ex) { t.setError(ex instanceof NumberFormatException ? t.getContext().getString(R.string.a_number) : ex.getMessage()); }
        }
    }

    private void trySet(String key, String value) {
        try { e.applySetting(key, value, true); } catch (RuntimeException ex) { e.setStatus(ex.getMessage()); }
    }

    // --- trend ---------------------------------------------------------------------------

    /** Line chart of the monitoring history: scene max and min, then the max of each area. */
    final class TrendView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        TrendView(android.content.Context c) {
            super(c);
            setContentDescription(tr(R.string.desc_trend));
        }

        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            float pad = dp(8), left = dp(44), bottom = h - dp(34), top = dp(8);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(dp(11));
            float[][] s = e.monitor.snapshot();
            if (s.length < 2) {
                p.setColor(MUTED);
                cv.drawText(e.monitor.active() ? tr(R.string.trend_collecting) : tr(R.string.trend_empty), left, h / 2f, p);
                return;
            }
            int series = 2 + th.regionStats.length;
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            for (float[] r : s)
                for (int k = 1; k <= series; k++) {
                    int col = k <= 2 ? k : 4 + (k - 2);
                    if (col >= r.length || Float.isNaN(r[col])) continue;
                    lo = Math.min(lo, r[col]); hi = Math.max(hi, r[col]);
                }
            if (hi - lo < 1) { hi += 0.5f; lo -= 0.5f; }
            float t0 = s[0][0], t1 = s[s.length - 1][0];
            // recessive grid: three hairlines with labels in muted ink
            p.setStrokeWidth(1);
            for (int i = 0; i <= 2; i++) {
                float v = lo + (hi - lo) * i / 2f, y = bottom - (v - lo) / (hi - lo) * (bottom - top);
                p.setColor(RULE);
                cv.drawLine(left, y, w - pad, y, p);
                p.setColor(MUTED);
                cv.drawText(th.num(v), 0, y + dp(4), p);
            }
            p.setColor(MUTED);
            cv.drawText(tr(R.string.trend_shown, duration(t1 - t0)), left, h - dp(20), p);
            // lines
            p.setStrokeWidth(dp(2));
            p.setStyle(Paint.Style.STROKE);
            for (int k = 1; k <= series; k++) {
                int col = k <= 2 ? k : 4 + (k - 2);
                p.setColor(SERIES[k - 1]);
                android.graphics.Path path = new android.graphics.Path();
                // up to 20000 samples on ~1000 pixels: one vertical stroke per pixel column, from its lowest to its
                // highest value, so no peak is lost
                float kx = (w - pad - left) / Math.max(1e-3f, t1 - t0), ky = (bottom - top) / (hi - lo);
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
                }
                cv.drawPath(path, p);
            }
            p.setStyle(Paint.Style.FILL);
            // legend: identity never by color alone
            float lx = left;
            for (int k = 1; k <= series; k++) {
                String name = k == 1 ? tr(R.string.lbl_max) : k == 2 ? tr(R.string.lbl_min) : tr(R.string.trend_area, k - 2);
                p.setColor(SERIES[k - 1]);
                cv.drawRect(lx, h - dp(10), lx + dp(10), h - dp(2), p);
                p.setColor(INK);
                cv.drawText(name, lx + dp(13), h - dp(2), p);
                lx += dp(16) + p.measureText(name) + dp(8);
            }
        }

        private String duration(float sec) {
            if (sec < 120) return String.format(Locale.US, "%.0f s", sec);
            if (sec < 7200) return String.format(Locale.US, "%.0f min", sec / 60);
            return String.format(Locale.US, "%.1f h", sec / 3600);
        }
    }
}
