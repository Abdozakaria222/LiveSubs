package com.abdo.livesubs;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import com.abdo.livesubs.capture.Root;
import com.abdo.livesubs.capture.SourcePicker;
import com.abdo.livesubs.core.SentenceTracker;
import com.abdo.livesubs.engine.LiveEngine;
import com.abdo.livesubs.link.LinkClient;
import com.abdo.livesubs.link.LinkServer;
import com.abdo.livesubs.ui.CaptionBus;
import com.abdo.livesubs.ui.OverlayWindow;

import java.io.IOException;

/**
 * Keeps the translation running while the viewer watches another app. Three jobs:
 * <ul>
 *   <li>LIVE: listen to this device and draw the subtitles here;</li>
 *   <li>LISTEN: a phone next to the television listens and sends the lines to the receiver;</li>
 *   <li>SCREEN: the receiver only draws what such a phone sends.</li>
 * </ul>
 */
public final class CaptionService extends Service {

    public static final int OFF = 0, LIVE = 1, LISTEN = 2, SCREEN = 3;
    private static final String CHANNEL = "captions";
    private static final String STOP = "com.abdo.livesubs.STOP";
    private static final String X_MODE = "mode", X_CODE = "code", X_DATA = "data", X_HOST = "host";

    /** What the settings screen shows about the running service. */
    public static volatile int mode = OFF;
    public static volatile String sourceLabel = "";
    public static volatile LiveEngine engine;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private OverlayWindow overlay;
    private SourcePicker picker;
    private LiveEngine live;
    private MediaProjection projection;
    private LinkClient client;
    private LinkServer server;
    private PowerManager.WakeLock wake;
    private WifiManager.MulticastLock multicast;

    // ------------------------------------------------------------------ starting and stopping

    public static void startLive(Context c, int resultCode, Intent projectionData) {
        Intent i = new Intent(c, CaptionService.class).putExtra(X_MODE, LIVE).putExtra(X_CODE, resultCode);
        if (projectionData != null) i.putExtra(X_DATA, projectionData);
        c.startForegroundService(i);
    }

    public static void startListen(Context c, String host) {
        c.startForegroundService(new Intent(c, CaptionService.class).putExtra(X_MODE, LISTEN).putExtra(X_HOST, host));
    }

    public static void startScreen(Context c) {
        c.startForegroundService(new Intent(c, CaptionService.class).putExtra(X_MODE, SCREEN));
    }

    public static void stop(Context c) { c.stopService(new Intent(c, CaptionService.class)); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i == null) {
            // the system ended the process in the middle of a film and has now brought the service back
            stopSelf();
            if (new Prefs(this).mayRestart() && Settings.canDrawOverlays(this)) {
                Journal.add("restarted by the system");
                startActivity(new Intent(this, MainActivity.class).putExtra("start_now", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            return START_NOT_STICKY;
        }
        if (STOP.equals(i.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        int wanted = i.getIntExtra(X_MODE, LIVE);
        Intent data = i.getParcelableExtra(X_DATA);
        foreground(wanted, data != null);
        tearDown();
        prefs = new Prefs(this);
        mode = wanted;
        try {
            if (wanted == LIVE) beginLive(i.getIntExtra(X_CODE, 0), data);
            else if (wanted == LISTEN) beginListen(i.getStringExtra(X_HOST));
            else beginScreen();
        } catch (Exception e) {
            Journal.add("start", e);
            CaptionBus.status("تعذّر التشغيل: " + e.getMessage(), 0);
            stopSelf();
            return START_NOT_STICKY;
        }
        prefs.put(Prefs.RUNNING, wanted == LIVE);
        return wanted == LIVE ? START_STICKY : START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        tearDown();
        if (mode != OFF) new Prefs(this).put(Prefs.RUNNING, false);
        mode = OFF;
        CaptionBus.closed();
        super.onDestroy();
    }

    private void tearDown() {
        if (picker != null) { picker.stop(); picker = null; }
        if (live != null) { live.close(); live = null; }
        engine = null;
        sourceLabel = "";
        if (client != null) { client.close(); client = null; }
        if (server != null) { server.stop(); server = null; }
        if (projection != null) { projection.stop(); projection = null; }
        if (overlay != null) { overlay.remove(); overlay = null; }
        if (wake != null && wake.isHeld()) wake.release();
        if (multicast != null && multicast.isHeld()) multicast.release();
        main.removeCallbacksAndMessages(null);
    }

    // ------------------------------------------------------------------ live on this device

    private void beginLive(int code, Intent data) {
        showOverlay();
        if (data != null) {
            projection = getSystemService(MediaProjectionManager.class).getMediaProjection(code, data);
            if (projection != null) {
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() { Journal.add("projection stopped"); }
                }, main);
            }
        }
        live = engine = new LiveEngine(this, prefs, true, output);
        final LiveEngine e = live;
        boolean root = getSharedPreferences(Prefs.FILE, MODE_PRIVATE).getBoolean("root", false) && Root.present();
        picker = new SourcePicker(this, prefs.source(), projection, root, new SourcePicker.Listener() {
            @Override public void pcm(short[] d, int frames, int rate, int ch) { e.feed(d, frames, rate, ch); }
            @Override public void trying(String label, int i, int n, int round) {
                if (round == 0) say("أبحث عن صوت القناة: " + label + (n > 1 ? " (" + i + "/" + n + ")" : ""), 0);
            }
            @Override public void found(String label) {
                sourceLabel = label;
                say("تم التقاط الصوت: " + label, 2500);
            }
            @Override public void nothing(int round) {
                sourceLabel = "";
                if (round == 0) say("لا أسمع صوت القناة. شغّل قناة بصوت، أو استخدم «الهاتف كميكروفون»", 12000);
            }
            @Override public void failed(String why) {
                sourceLabel = "";
                Journal.add("no source: " + why);
                say("لا يسمح الجهاز بالتقاط الصوت. افتح التطبيق واختر «الهاتف كميكروفون»", 0);
            }
        });
        picker.start();
    }

    // ------------------------------------------------------------------ phone listens, receiver shows

    private void beginListen(String host) {
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "livesubs:listen");
        wake.acquire(6 * 60 * 60 * 1000L);
        if (host != null && !host.isEmpty()) {
            client = new LinkClient(host, LinkServer.PORT, Build.MODEL, new LinkClient.Events() {
                @Override public void connected() { say("متصل بالريسيفر", 2500); }
                @Override public void lost(String why) { say("انقطع الاتصال بالريسيفر، أعيد المحاولة…", 0); }
            });
        }
        live = engine = new LiveEngine(this, prefs, true, output);
        final LiveEngine e = live;
        picker = new SourcePicker(this, SourcePicker.MIC, null, false, new SourcePicker.Listener() {
            @Override public void pcm(short[] d, int frames, int rate, int ch) { e.feed(d, frames, rate, ch); }
            @Override public void trying(String label, int i, int n, int round) { }
            @Override public void found(String label) {
                sourceLabel = label;
                say("أسمع التلفزيون", 2500);
            }
            @Override public void nothing(int round) { }
            @Override public void failed(String why) { say("تعذّر فتح الميكروفون", 0); }
        });
        picker.start();
        main.postDelayed(() -> {
            if (sourceLabel.isEmpty()) say("لا أسمع صوتًا بعد. قرّب الهاتف من سماعة التلفزيون", 0);
        }, 12_000);
    }

    private void beginScreen() throws IOException {
        showOverlay();
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi != null) {
            multicast = wifi.createMulticastLock("livesubs");
            multicast.setReferenceCounted(false);
            multicast.acquire();
        }
        server = new LinkServer(Build.MODEL, new LinkServer.Captions() {
            @Override public void connected(String phone) { say("متصل بالهاتف " + phone, 3000); }
            @Override public void partial(long id, String ar) { output.partial(id, ar); }
            @Override public void done(long id, String ar) { draw(id, ar, true); }
            @Override public void status(String t, int ms) { say(t, ms); }
            @Override public void disconnected() { waiting(); }
        }, null);
        server.start(LinkServer.PORT);
        waiting();
    }

    private void waiting() {
        String a = LinkClient.myAddress();
        say("في انتظار الهاتف" + (a == null ? "" : "  " + a), 0);
        main.post(() -> { if (overlay != null) overlay.clear(); });
    }

    // ------------------------------------------------------------------ output

    private final LiveEngine.Output output = new LiveEngine.Output() {
        @Override public void partial(long id, String ar) { draw(id, ar, false); }
        @Override public void done(SentenceTracker.Piece p, String source, String ar) { draw(p.id, ar, true); }
        @Override public void status(String t, int ms) { say(t, ms); }
    };

    private void draw(long id, String ar, boolean last) {
        if (client != null) { if (last) client.done(id, ar); else client.partial(id, ar); }
        CaptionBus.caption(id, ar, last);
        main.post(() -> {
            if (overlay == null) return;
            if (last) overlay.done(id, ar); else overlay.partial(id, ar);
        });
    }

    private void say(String t, int ms) {
        if (client != null && mode == LISTEN) client.status(t, ms);
        CaptionBus.status(t, ms);
        main.post(() -> { if (overlay != null) overlay.status(t, ms); });
    }

    private void showOverlay() {
        if (!Settings.canDrawOverlays(this)) return;        // the small floating window is used instead
        OverlayWindow w = new OverlayWindow(this, prefs);
        if (w.attached()) overlay = w;
    }

    private void foreground(int wanted, boolean withProjection) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "الترجمة المباشرة", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, CaptionService.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open = PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(wanted == LISTEN ? "الهاتف يستمع إلى التلفزيون" : "الترجمة تعمل")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "إيقاف", stop).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(7, n);
            return;
        }
        int type = 0;
        if (withProjection) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        boolean mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED && wanted != SCREEN;
        if (mic && Build.VERSION.SDK_INT >= 30) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (type == 0 && Build.VERSION.SDK_INT >= 34) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (type == 0) startForeground(7, n);
        else startForeground(7, n, type);
    }
}
