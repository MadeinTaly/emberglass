package app.emberglass;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Keeps the process, the CPU and Wi-Fi alive while monitoring, so logging and the web server
 * keep running with the screen off. The notification shows the live reading and a stop action.
 */
public class MonitorService extends Service {
    private static final String CHANNEL = "monitor", STOP = "app.emberglass.STOP_MONITOR";
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private final Handler h = new Handler(Looper.getMainLooper());
    /** The engine this service kept alive; onDestroy must not create one through Engine.get(). */
    private Engine engine;
    /** True between a successful startForeground() and onDestroy(): stopService() before that crashes on API 26+. */
    static volatile boolean inForeground;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        Engine e = Engine.get(this);
        engine = e;
        if (intent != null && STOP.equals(intent.getAction())) {   // Stop in the notification ends both jobs
            e.applySetting("backgroundStream", "0", true);
            e.stopMonitoring();
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Monitoring", NotificationManager.IMPORTANCE_LOW));
        // After startForegroundService() the service must call startForeground() even when it is about to
        // stop, or the system kills the app ("did not then call startForeground").
        boolean needed = e.monitor.active() || e.backgroundStream;
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, build(e), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(1, build(e));
            inForeground = true;
        } catch (RuntimeException ex) {   // ForegroundServiceStartNotAllowedException / SecurityException (Android 12+, 14+)
            e.setStatus("background service not allowed: " + ex.getMessage());
            needed = false;
        }
        if (!needed) { stopSelf(); return START_NOT_STICKY; }
        // after a START_STICKY restart the process is new: reopen the camera (no-op if it is open)
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            e.findCamera();
        if (wake == null) {
            wake = ((PowerManager) getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "emberglass:monitor");
            wake.setReferenceCounted(false);
            wake.acquire();
            h.post(update);
        }
        syncWifi(e);
        return START_STICKY;
    }

    /**
     * The high-performance Wi-Fi lock costs battery: hold it only while background streaming serves live
     * video; monitoring alone just logs locally (the CPU wake lock is enough).
     */
    private void syncWifi(Engine e) {
        if (e.backgroundStream) {
            if (wifi == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm == null) return;
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "emberglass:stream");
                wifi.setReferenceCounted(false);
            }
            if (!wifi.isHeld()) wifi.acquire();
        } else if (wifi != null && wifi.isHeld()) {
            wifi.release();
        }
    }

    /** True if this app still has an activity (any task with activities); errs on the side of true. */
    private boolean activityAlive() {
        android.app.ActivityManager am = getSystemService(android.app.ActivityManager.class);
        if (am == null) return true;
        try {
            for (android.app.ActivityManager.AppTask t : am.getAppTasks()) {
                android.app.ActivityManager.RecentTaskInfo i = t.getTaskInfo();
                if (i != null && i.numActivities > 0) return true;
            }
        } catch (RuntimeException ex) {
            return true;
        }
        return false;
    }

    private final Runnable update = new Runnable() {
        @Override public void run() {
            Engine e = Engine.get(MonitorService.this);
            if (!e.monitor.active() && !e.backgroundStream) { stopSelf(); return; }   // both jobs ended elsewhere
            syncWifi(e);   // background streaming may have been switched on or off
            getSystemService(NotificationManager.class).notify(1, build(e));
            h.postDelayed(this, 10_000);
        }
    };

    private Notification build(Engine e) {
        Thermal th = e.th;
        String text = th.warming || th.frames == 0 ? e.status
                : (th.alarm ? "ALARM. " : "") + "Max " + th.fmt(th.max) + ", min " + th.fmt(th.min)
                + (e.monitor.active() ? ", " + e.monitor.rows() + " samples" : "");
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), imm);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, MonitorService.class).setAction(STOP), imm);
        return b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(e.monitor.active() ? "Emberglass monitoring" : "Emberglass streaming")
                .setContentText(text + "  http://" + Engine.ip() + ":" + Engine.PORT)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    @Override public void onDestroy() {
        inForeground = false;
        h.removeCallbacks(update);
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        wake = null;
        wifi = null;
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        // Stopped from the web page or the notification with the app already closed: nothing owns the
        // camera and the web server any more, and without the notification they would run invisibly.
        Engine e = engine;
        engine = null;
        if (e != null && !e.monitor.active() && !e.backgroundStream && !e.recorder.running() && !activityAlive()) e.shutdown();
        super.onDestroy();
    }
}
