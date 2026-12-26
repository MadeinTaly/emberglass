package app.emberglass;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

/** The settings: a list of topics, each with its present value, and a page for each. Everything applies at once. */
final class SettingsScreen {
    private static final int CORRECTIONS = 0, ALARM = 1, IMAGE = 2, UNITS = 3, MONITORING = 4, WEB = 5, PHONE = 6, UPDATES = 7;
    private static final int[] TITLES = {R.string.s_corrections, R.string.s_alarm, R.string.set_on_image, R.string.set_units,
            R.string.set_monitoring, R.string.set_web, R.string.set_phone, R.string.set_updates};

    private final MainActivity a;
    private final Engine e;
    private final Thermal th;
    private final Dialog dialog;
    private final ScrollView scroll;
    private LinearLayout list;
    private int page = -1;
    private EditText pin;

    SettingsScreen(MainActivity a) {
        this.a = a;
        e = a.e;
        th = a.th;
        scroll = new ScrollView(a);
        scroll.setBackgroundColor(Look.BG);
        scroll.setFillViewport(true);
        dialog = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar) {
            @Override public void onBackPressed() { back(); }
        };
    }

    Dialog open(int page) {
        dialog.setContentView(scroll);
        dialog.getWindow().setStatusBarColor(Look.BG);
        dialog.getWindow().setNavigationBarColor(Look.BG);
        dialog.setOnDismissListener(d -> { savePin(); a.settingsClosed(); });
        go(page);
        dialog.show();
        return dialog;
    }

    private void back() { if (page < 0) dialog.dismiss(); else go(-1); }

    private void savePin() {
        if (pin == null) return;
        try { if (!pin.getText().toString().equals(e.webPin)) e.applySetting("webPin", pin.getText().toString(), true); }
        catch (RuntimeException ex) { a.toast(a.tr(R.string.pin_kept)); }
        pin = null;
    }

    private void go(int to) {
        savePin();
        page = to;
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(a.dp(20), 0, a.dp(20), a.dp(24));
        ImageView up = new ImageView(a);
        up.setImageResource(R.drawable.ic_back);
        up.setScaleType(ImageView.ScaleType.CENTER);
        up.setBackground(Look.touch(Look.RAISED, a.dp(22)));
        up.setContentDescription(a.tr(R.string.s_back));
        up.setOnClickListener(v -> back());
        if (to < 0) { home(up); } else {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(44), a.dp(44));
            lp.topMargin = a.dp(14);
            list.addView(up, lp);
            TextView t = a.text(28, Look.INK);
            t.setTypeface(Look.strong);
            t.setText(TITLES[to]);
            t.setPadding(0, a.dp(16), 0, a.dp(8));
            list.addView(t);
            fill(to);
        }
        scroll.removeAllViews();
        scroll.addView(list);
        scroll.scrollTo(0, 0);
    }

    private void home(View up) {
        FrameLayout head = new FrameLayout(a);
        ImageView lens = new ImageView(a);
        boolean on = e.cam != null || e.replaying;
        lens.setImageResource(on ? R.drawable.lens_hot : R.drawable.lens_cold);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(a.dp(168), a.dp(168), Gravity.END | Gravity.CENTER_VERTICAL);
        head.addView(lens, lp);
        lp = new FrameLayout.LayoutParams(a.dp(44), a.dp(44));
        lp.topMargin = a.dp(14);
        head.addView(up, lp);
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView name = a.text(22, Look.INK), state = a.text(14, Look.MUTED);
        name.setTypeface(Look.strong);
        name.setText(R.string.s_camera);
        String more = e.serial.isEmpty() ? "" : "\nSN " + e.serial + "\n" + e.firmware;
        state.setText(on && th.camFps > 0 ? a.tr(R.string.s_connected, th.camFps) + more : e.status);
        words.addView(name);
        words.addView(state);
        lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lp.setMargins(0, 0, a.dp(150), a.dp(18));
        head.addView(words, lp);
        list.addView(head, new LinearLayout.LayoutParams(-1, a.dp(224)));

        row(CORRECTIONS, a.tr(R.string.s_corr_now, trim(e.corrEmissivity), trim(e.corrDistanceM)));
        row(ALARM, th.alarmOn ? a.tr(R.string.s_above, th.fmt(th.alarmC)) : a.tr(R.string.s_off));
        StringBuilder m = new StringBuilder();
        boolean[] is = {th.markMax, th.markMin, th.markCenter, th.markSpot};
        int[] names = {R.string.lbl_max, R.string.lbl_min, R.string.lbl_center, R.string.lbl_spot};
        for (int i = 0; i < 4; i++) if (is[i]) m.append(m.length() > 0 ? ", " : "").append(a.tr(names[i]).toLowerCase(Locale.getDefault()));
        row(IMAGE, m.length() == 0 ? a.tr(R.string.s_off) : m.substring(0, 1).toUpperCase(Locale.getDefault()) + m.substring(1));
        row(UNITS, a.tr(th.fahrenheit ? R.string.set_fahrenheit : R.string.set_celsius));
        row(MONITORING, a.tr(R.string.s_every, e.monitor.intervalSec) + (e.monitor.snapshotMin > 0 ? ", " + a.tr(R.string.s_photo_every, e.monitor.snapshotMin) : ""));
        row(WEB, "http://" + Engine.ip() + ":" + e.port + ", " + a.tr(e.webPin.isEmpty() ? R.string.s_no_pin : R.string.s_pin));
        row(PHONE, a.tr(e.backgroundStream ? R.string.s_background : R.string.s_foreground));
        if (Updater.available(a)) row(UPDATES, a.tr(R.string.s_version, Updater.versionName(a)));
        else { TextView v = help(""); v.setText(a.tr(R.string.s_version, Updater.versionName(a))); }
    }

    private static String trim(float v) { return v == Math.rint(v) ? String.valueOf((int) v) : String.format(Thermal.locale(), "%.2f", v); }

    private void row(int to, String now) {
        if (list.getChildCount() > 1) {
            View line = new View(a);
            line.setBackgroundColor(Look.RAISED);
            list.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, a.dp(1))));
        }
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(a.dp(62));
        r.setFocusable(true);
        r.setBackground(Look.touch(0, a.dp(8)));
        r.setOnClickListener(v -> go(to));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = a.text(16, Look.INK), n = a.text(14, Look.MUTED);
        t.setText(TITLES[to]);
        n.setText(now);
        words.addView(t);
        words.addView(n);
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView next = new ImageView(a);
        next.setImageResource(R.drawable.ic_next);
        next.setAlpha(0.6f);
        r.addView(next);
        list.addView(r);
    }

    private void fill(int which) {
        switch (which) {
            case CORRECTIONS: {
                help(a.tr(R.string.set_corrections));
                EditText ems = plain(R.string.set_emissivity, "emissivity", e.corrEmissivity);
                label(R.string.set_material);
                android.widget.Spinner s = new android.widget.Spinner(a);
                String[] mats = new String[Pro.MATERIALS.length + 1];
                mats[0] = a.tr(R.string.set_choose_material);
                System.arraycopy(a.getResources().getStringArray(R.array.materials), 0, mats, 1, Pro.MATERIALS.length);   // same order
                android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(a, android.R.layout.simple_spinner_item, mats);
                ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                s.setAdapter(ad);
                s.setMinimumHeight(a.dp(48));
                s.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
                    public void onItemSelected(android.widget.AdapterView<?> v, View i, int pos, long id) {
                        if (pos > 0) ems.setText(String.valueOf(Pro.materialEmissivity(Pro.MATERIALS[pos - 1])));
                    }
                    public void onNothingSelected(android.widget.AdapterView<?> v) { }
                });
                list.addView(s);
                temperature(R.string.set_reflected, "reflectedC", e.corrReflectedC);
                temperature(R.string.pro_air, "airC", th.airC);
                plain(R.string.set_distance, "distanceM", e.corrDistanceM);
                break;
            }
            case ALARM:
                toggle(R.string.set_alarm_on, "alarmOn", th.alarmOn);
                temperature(R.string.set_threshold, "alarmC", th.alarmC);
                plain(R.string.set_rate_alarm, "rateAlarm", th.rateAlarm);
                break;
            case IMAGE:
                toggle(R.string.set_mark_max, "markMax", th.markMax);
                toggle(R.string.set_mark_min, "markMin", th.markMin);
                toggle(R.string.set_mark_center, "markCenter", th.markCenter);
                toggle(R.string.set_mark_spot, "markSpot", th.markSpot);
                toggle(R.string.set_scale_bar, "scaleBar", th.scaleBar);
                toggle(R.string.set_mirror, "mirror", th.mirror);
                toggle(R.string.set_range_lock, "rangeLock", th.rangeLock);
                temperature(R.string.set_scale_from, "rangeLo", th.rangeLo);
                temperature(R.string.set_scale_to, "rangeHi", th.rangeHi);
                break;
            case UNITS: {
                TextView[] b = a.choice(list, R.string.set_units, new String[]{"°C", "°F"}, i -> { a.trySet("fahrenheit", i == 1 ? "1" : "0"); go(UNITS); });
                for (int i = 0; i < 2; i++) {
                    boolean on = i == 1 == th.fahrenheit;
                    b[i].setTextColor(on ? Look.BG : Look.INK);
                    b[i].setBackground(Look.touch(on ? Look.INK : 0, a.dp(22)));
                    b[i].setSelected(on);
                }
                break;
            }
            case MONITORING:
                plain(R.string.set_log_every, "logInterval", e.monitor.intervalSec);
                plain(R.string.set_timelapse, "snapshotMin", e.monitor.snapshotMin);
                help(a.tr(R.string.set_monitor_where));
                break;
            case WEB:
                help("http://" + Engine.ip() + ":" + e.port).setTextIsSelectable(true);
                toggle(R.string.set_remote, "remoteControl", e.remoteControl);
                pin = a.field(list, a.tr(R.string.set_pin), e.webPin, InputType.TYPE_CLASS_NUMBER);
                break;
            case PHONE: {
                toggle(R.string.set_keep_screen, "keepScreenOn", e.keepScreenOn);
                toggle(R.string.set_background, "backgroundStream", e.backgroundStream);
                toggle(R.string.set_record_raw, "recordRaw", e.recordRaw);
                TextView b = a.button(a.tr(R.string.set_battery), v -> a.askBattery(true));
                b.setBackground(Look.touch(Look.RAISED, a.dp(24)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, a.dp(48));
                lp.topMargin = a.dp(12);
                list.addView(b, lp);
                help(e.status + String.format(Thermal.locale(), a.tr(R.string.info_camera), th.camFps, th.fps, "SDK " + android.os.Build.VERSION.SDK_INT)
                        + (e.vtemp >= 0 ? a.tr(R.string.sensor_counter, e.vtemp) : ""));
                break;
            }
            default:
                toggle(R.string.set_upd_check, Updater.enabled(a), on -> { Updater.setEnabled(a, on); Updater.check(a); });
                toggle(R.string.set_upd_beta, Updater.beta(a), on -> { Updater.setBeta(a, on); Updater.check(a); });
        }
    }

    private TextView help(String s) {
        TextView t = a.text(14, Look.MUTED);
        t.setText(s);
        t.setPadding(0, a.dp(10), 0, a.dp(10));
        list.addView(t);
        return t;
    }

    private void label(int id) { TextView l = a.text(14, Look.MUTED); l.setText(id); list.addView(l); }

    private void toggle(int label, String key, boolean value) {
        toggle(label, value, on -> {
            a.trySet(key, on ? "1" : "0");
            if (on && key.equals("backgroundStream")) { a.askNotifications(); a.askBattery(true); }   // runs a foreground service
        });
    }

    private void toggle(int label, boolean value, java.util.function.Consumer<Boolean> change) {
        android.widget.Switch sw = new android.widget.Switch(a);
        sw.setText(label);
        sw.setTextColor(Look.INK);
        sw.setTextSize(16);
        sw.setTypeface(Look.text);
        sw.setSwitchPadding(a.dp(16));
        sw.setChecked(value);
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{Look.INK, Look.MUTED}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{0xff8f989e, Look.LINE}));
        sw.setMinHeight(a.dp(56));
        sw.setOnCheckedChangeListener((b, on) -> change.accept(on));
        list.addView(sw, new LinearLayout.LayoutParams(-1, -2));
    }

    /** A temperature field shown in the current unit; the engine always stores Celsius. */
    private void temperature(int label, String key, float celsius) {
        boolean f = th.fahrenheit;
        EditText t = a.field(list, a.tr(label) + (f ? " (°F)" : " (°C)"), String.format(Locale.US, "%.1f", f ? celsius * 9 / 5 + 32 : celsius),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        t.addTextChangedListener(new Watcher(t, s -> {
            float v = Float.parseFloat(s);
            e.applySetting(key, String.format(Locale.US, "%.2f", f ? (v - 32) * 5 / 9 : v), true);
        }));
    }

    private EditText plain(int label, String key, float value) {
        EditText t = a.field(list, a.tr(label), value == Math.rint(value) ? String.valueOf((int) value) : String.valueOf(value),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        t.addTextChangedListener(new Watcher(t, s -> e.applySetting(key, s, true)));
        return t;
    }

    interface Apply { void apply(String s); }

    /** Applies a field as the user types; shows the engine's range message on bad input. */
    private static final class Watcher implements android.text.TextWatcher {
        final EditText t;
        final Apply a;
        Watcher(EditText t, Apply a) { this.t = t; this.a = a; }
        public void beforeTextChanged(CharSequence c, int s, int b, int n) { }
        public void onTextChanged(CharSequence c, int s, int b, int n) { }
        public void afterTextChanged(android.text.Editable ed) {
            try { a.apply(ed.toString().replace(',', '.')); t.setError(null); }
            catch (RuntimeException ex) { t.setError(ex instanceof NumberFormatException ? t.getContext().getString(R.string.a_number) : ex.getMessage()); }
        }
    }
}
