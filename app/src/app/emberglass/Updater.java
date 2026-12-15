package app.emberglass;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;

/**
 * Update check at start from the GitHub releases, installed through PackageInstaller (Android still asks to confirm).
 * Off on F-Droid installs and in FDROID=1 builds. Prefs: "upd" (check, default on), "updAuto" (install without our
 * question: "Don't ask again" + Update; "Don't ask again" + Not now turns "upd" off), "updBeta" (also take pre-releases;
 * default on when this copy is a pre-release). Android cannot downgrade, so leaving beta waits for a newer stable.
 */
final class Updater {
    static final String REPO = "MadeinTaly/emberglass";
    private static final String APK = "emberglass";   // only "emberglass*.apk" release assets are taken
    private static final String TAG = "Updater";
    private static final long EVERY_MS = 6 * 3600 * 1000L;
    private static long lastCheck;
    private static volatile boolean busy;
    private static Boolean available;
    private static Intent pendingConfirm;   // installer confirmation that arrived while the app was in the background

    private Updater() { }

    static boolean available(Context c) {
        if (available == null) {
            boolean ok = false;
            if (!fromFdroid(c)) {
                try {
                    String[] p = c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_PERMISSIONS).requestedPermissions;
                    ok = p != null && Arrays.asList(p).contains("android.permission.REQUEST_INSTALL_PACKAGES");
                } catch (Exception ignored) { }
            }
            available = ok;
        }
        return available;
    }

    private static boolean fromFdroid(Context c) {
        String i = null;
        try { i = c.getPackageManager().getInstallerPackageName(c.getPackageName()); } catch (RuntimeException ignored) { }
        return i != null && (i.startsWith("org.fdroid.") || i.equals("com.looker.droidify") || i.equals("com.machiav3lli.fdroid"));
    }

    static boolean enabled(Context c) { return prefs(c).getBoolean("upd", true); }

    /** Turning the check back on also brings the question back. */
    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("upd", on).putBoolean("updAuto", false).apply();
        lastCheck = 0;
    }

    static boolean beta(Context c) { return prefs(c).getBoolean("updBeta", versionName(c).contains("-")); }

    static void setBeta(Context c, boolean on) {
        prefs(c).edit().putBoolean("updBeta", on).apply();
        lastCheck = 0;
    }

    static String versionName(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v != null ? v : "";
        } catch (Exception e) { return ""; }
    }

    /** From onResume: at most one check every 6 hours per process. */
    static void check(Activity a) {
        if (pendingConfirm != null) showConfirm(a, pendingConfirm);
        if (busy || System.currentTimeMillis() - lastCheck < EVERY_MS || !enabled(a) || !available(a)) return;
        busy = true;
        new Thread(() -> run(a), "update-check").start();
    }

    private static void run(Activity a) {
        try {
            String mine = versionName(a);
            boolean beta = beta(a);
            String skip = prefs(a).getBoolean("updAuto", false) ? prefs(a).getString("updSkip", "") : "";
            JSONArray rels = new JSONArray(get("https://api.github.com/repos/" + REPO + "/releases?per_page=20"));
            lastCheck = System.currentTimeMillis();   // only after an answer: a start before Wi-Fi retries
            String best = mine, bestUrl = null;
            // newest by version, not by date: a backport published later must not hide a newer release
            for (int i = 0; i < rels.length(); i++) {
                JSONObject r = rels.getJSONObject(i);
                if (r.optBoolean("draft") || (r.optBoolean("prerelease") && !beta)) continue;
                String tag = r.getString("tag_name").replaceFirst("^v", "");
                if (Semver.compare(tag, best) <= 0 || tag.equals(skip)) continue;
                JSONArray assets = r.getJSONArray("assets");
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject as = assets.getJSONObject(j);
                    String name = as.getString("name"), url = as.getString("browser_download_url");
                    if (name.startsWith(APK) && name.endsWith(".apk")
                            && url.startsWith("https://github.com/" + REPO + "/releases/download/")) {
                        best = tag;
                        bestUrl = url;
                        break;
                    }
                }
            }
            Debug.log("updater: mine " + mine + ", beta " + beta + ", newer " + (bestUrl != null ? best : "none"));
            if (bestUrl != null) {
                String v = best, u = bestUrl;
                a.runOnUiThread(() -> offer(a, v, u));
            }
        } catch (Exception e) {
            Log.w(TAG, "check failed: " + e);
            Debug.log("updater: check failed: " + e);
        } finally {
            busy = false;
        }
    }

    private static void offer(Activity a, String version, String url) {
        if (a.isFinishing() || a.isDestroyed()) return;
        if (prefs(a).getBoolean("updAuto", false)) { install(a, url, version); return; }
        CheckBox again = new CheckBox(a);
        again.setText(R.string.upd_dont_ask);
        int p = (int) (20 * a.getResources().getDisplayMetrics().density);
        FrameLayout box = new FrameLayout(a);
        box.setPadding(p, p / 2, p, 0);
        box.addView(again);
        DialogInterface.OnClickListener click = (d, which) -> {
            boolean stop = again.isChecked();
            if (which == DialogInterface.BUTTON_POSITIVE) {
                if (stop) prefs(a).edit().putBoolean("updAuto", true).apply();
                install(a, url, version);
            } else if (stop) {
                prefs(a).edit().putBoolean("upd", false).apply();
                Toast.makeText(a, R.string.upd_off, Toast.LENGTH_LONG).show();
            }
        };
        new AlertDialog.Builder(a)
                .setTitle(R.string.upd_title)
                .setMessage(a.getString(R.string.upd_message, version))
                .setView(box)
                .setPositiveButton(R.string.upd_update, click)
                .setNegativeButton(R.string.upd_not_now, click)
                .show();
    }

    private static void install(Context c, String url, String version) {
        Debug.log("updater: install " + version);
        Toast.makeText(c, R.string.upd_downloading, Toast.LENGTH_SHORT).show();
        Context app = c.getApplicationContext();
        new Thread(() -> download(app, url, version), "update-install").start();
    }

    private static void download(Context c, String url, String version) {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        int id = -1;
        try {
            PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sp.setAppPackageName(c.getPackageName());
            id = pi.createSession(sp);
            PackageInstaller.Session s = pi.openSession(id);
            HttpURLConnection h = open(url);
            try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("base.apk", 0, h.getContentLengthLong())) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                s.fsync(out);
            } finally {
                h.disconnect();
            }
            // FLAG_MUTABLE (API 31): the installer adds the status extras to this intent
            PendingIntent done = PendingIntent.getBroadcast(c, id, new Intent(c, Done.class).putExtra("v", version),
                    PendingIntent.FLAG_UPDATE_CURRENT | 0x02000000);
            s.commit(done.getIntentSender());
            s.close();
        } catch (Exception e) {
            Log.w(TAG, "install failed: " + e);
            Debug.log("updater: install failed: " + e);
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, R.string.upd_failed, Toast.LENGTH_LONG).show());
            if (id >= 0) try { pi.abandonSession(id); } catch (RuntimeException ignored) { }
        }
    }

    /** Android's install confirmation is blocked from the background: it waits for check() in onResume. */
    private static void showConfirm(Context c, Intent confirm) {
        ActivityManager.RunningAppProcessInfo me = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(me);
        if (me.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            pendingConfirm = confirm;
            return;
        }
        pendingConfirm = null;
        try { c.startActivity(confirm); } catch (RuntimeException e) { Debug.log("updater: confirm failed: " + e); }
    }

    /** Installer status. Declared in the manifest. */
    public static final class Done extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            Debug.log("updater: install status " + status);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) showConfirm(c, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                // declined in Android's dialog: without our question it would download again every 6 hours
                if (prefs(c).getBoolean("updAuto", false)) prefs(c).edit().putString("updSkip", i.getStringExtra("v")).apply();
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                Log.w(TAG, "status " + status + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                Toast.makeText(c, R.string.upd_failed, Toast.LENGTH_LONG).show();
            }
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        h.setRequestProperty("User-Agent", REPO);
        if (h.getResponseCode() != 200) throw new IOException("HTTP " + h.getResponseCode() + " " + url);
        return h;
    }

    private static String get(String url) throws IOException {
        HttpURLConnection h = open(url);
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("updater", Context.MODE_PRIVATE); }
}
