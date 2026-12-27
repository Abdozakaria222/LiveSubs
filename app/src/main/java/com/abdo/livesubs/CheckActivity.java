package com.abdo.livesubs;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.abdo.livesubs.capture.MicSource;
import com.abdo.livesubs.capture.Root;
import com.abdo.livesubs.engine.ModelStore;
import com.abdo.livesubs.engine.PocketTranslator;
import com.abdo.livesubs.engine.WebTranslator;
import com.abdo.livesubs.link.LinkClient;
import com.abdo.livesubs.link.LinkServer;
import com.abdo.livesubs.speech.SherpaEngine;
import com.abdo.livesubs.ui.Kit;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Random;

/** Tells the owner in plain words what will work on this box, and offers the full report to a computer. */
public final class CheckActivity extends Activity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout list;
    private LinkServer server;
    private volatile boolean open = true;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        list = Kit.column(this);
        int side = Kit.dp(this, getResources().getConfiguration().screenWidthDp < 600 ? 20 : 48);
        list.setPadding(side, Kit.dp(this, 30), side, Kit.dp(this, 30));
        list.addView(Kit.text(this, "فحص الجهاز", 26, Kit.TEXT, true));

        line("الجهاز", Build.MANUFACTURER + " " + Build.MODEL + "، أندرويد " + Build.VERSION.RELEASE, 0);
        String clock = DeviceReport.maxClock();
        line("المعالج", Runtime.getRuntime().availableProcessors() + " أنوية، " + (clock.equals("?") ? "" : clock + "، ") + Build.SUPPORTED_ABIS[0], 0);

        boolean projection = DeviceReport.hasProjectionScreen(this);
        line("التقاط صوت التطبيقات", Build.VERSION.SDK_INT < 29 ? "يحتاج إلى أندرويد 10 أو أحدث"
                : projection ? "متاح" : "شاشة الموافقة محذوفة من هذا النظام", projection ? 1 : -1);
        boolean root = Root.present();
        boolean used = getSharedPreferences(Prefs.FILE, MODE_PRIVATE).getBoolean("root", false);
        line("الروت", root ? used ? "مفعّل" : "موجود، فعّله من «منح الصلاحيات بالروت» لالتقاط صوت قنوات الدش" : "غير موجود", root ? 1 : 0);
        boolean mic = MicSource.available(this);
        line("ميكروفون أو كارت صوت USB", mic ? "متصل" : "غير متصل", mic ? 1 : 0);
        boolean dish = DeviceReport.installed(this, MainActivity.T21_CHANNELS);
        if (dish) line("تطبيق قنوات الدش", "موجود", 1);
        TextView speed = line("سرعة التعرّف على الكلام", "جارٍ القياس…", 0);
        TextView online = line("ترجمة جوجل عبر الإنترنت", "جارٍ الفحص…", 0);
        TextView inside = line("الترجمة المدمجة (بلا إنترنت)", "جارٍ الفحص…", 0);
        new Thread(() -> {
            measure(speed);                                     // one after the other, or they would slow each other down
            if (open) checkInside(inside);
            if (open) checkOnline(online);
        }, "speed-test").start();

        TextView link = line("التقرير الكامل", "جارٍ التجهيز…", 0);
        try {
            server = new LinkServer(Build.MODEL, null, () -> DeviceReport.full(this));
            server.start(LinkServer.PORT);
            String a = LinkClient.myAddress();
            link.setText(a == null ? "وصّل الجهاز بالشبكة ثم أعد الفتح"
                    : "افتح هذا العنوان من هاتفك أو حاسوبك على الشبكة نفسها:   http://" + a + ":" + server.port());
        } catch (IOException e) {
            link.setText("أوقف «الهاتف كميكروفون» أولًا ثم أعد الفتح");
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Kit.INK);
        scroll.setFocusable(true);
        scroll.addView(list);
        setContentView(scroll);
    }

    /** @param state 1 good, -1 bad, 0 neutral */
    private TextView line(String name, String value, int state) {
        LinearLayout r = Kit.column(this);
        r.addView(Kit.text(this, name, 14, Kit.SOFT, false));
        TextView v = Kit.text(this, value, 18, state > 0 ? Kit.GOOD : state < 0 ? Kit.BAD : Kit.TEXT, true);
        v.setPadding(0, Kit.dp(this, 3), 0, 0);
        r.addView(v);
        list.addView(r, Kit.full(this, 16));
        return v;
    }

    private void measure(TextView v) {
        try {
            File dir = ModelStore.bundled(this, "en");
            int cores = Runtime.getRuntime().availableProcessors();
            StringBuilder s = new StringBuilder();
            double best = 99;
            for (int threads : cores >= 4 ? new int[]{2, 3} : new int[]{1, Math.max(1, cores)}) {
                if (!open) return;
                double rtf = rtf(dir, threads);
                Journal.add(String.format(Locale.US, "speed: %d threads, rtf %.3f", threads, rtf));
                best = Math.min(best, rtf);
            }
            final double b = best;
            main.post(() -> {
                String t = String.format(Locale.US, "%.1f", 1 / b);
                if (b < 0.6) { v.setText("ممتازة: أسرع من الكلام " + t + " مرة"); v.setTextColor(Kit.GOOD); }
                else if (b < 0.95) { v.setText("كافية: أسرع من الكلام " + t + " مرة"); v.setTextColor(Kit.AMBER); }
                else { v.setText("بطيئة على هذا المعالج، وسيُستخدم محرّك أخف تلقائيًا"); v.setTextColor(Kit.AMBER); }
            });
        } catch (Throwable t) {
            Journal.add("speed test", t);
            main.post(() -> { v.setText("تعذّر القياس: " + t.getMessage()); v.setTextColor(Kit.BAD); });
        }
    }

    private static final String TRIAL = "I told you not to open that door, but you never listen.";

    private void checkInside(TextView v) {
        PocketTranslator t = new PocketTranslator(this);
        boolean ok = false;
        try {
            ok = t.prepare(60_000) && t.translate(TRIAL, "en", "") != null && t.translate(TRIAL, "en", "") != null;
        } catch (Exception e) {
            Journal.add("built-in translation", e);
        }
        show(v, ok, t.lastMs, "لا تعمل على هذا النظام، وتُستخدم ترجمة ML Kit بدلًا منها");
        t.close();
    }

    private void checkOnline(TextView v) {
        WebTranslator t = new WebTranslator(this);
        boolean ok = false;
        try {
            t.prepare("en");
            for (int i = 0; i < 200 && open && !t.ready("en"); i++) Thread.sleep(100);
            ok = t.translate(TRIAL, "en", "") != null;
        } catch (Exception e) {
            Journal.add("online translation", e);
        }
        show(v, ok, t.lastMs, "لا تجيب الآن، وتُستخدم الترجمة المدمجة");
        t.close();
    }

    private void show(TextView v, boolean ok, long ms, String other) {
        main.post(() -> {
            v.setText(ok ? String.format(Locale.US, "تعمل: %.2f ثانية للجملة", ms / 1000.0) : other);
            v.setTextColor(ok ? Kit.GOOD : Kit.AMBER);
        });
    }

    private static double rtf(File dir, int threads) {
        SherpaEngine e = new SherpaEngine(dir, threads, 700, (tok, ms, p, now, end) -> { });
        try {
            Random r = new Random(1);
            float[] x = new float[1600];
            long t0 = 0;
            int blocks = 80;
            for (int i = -10; i < blocks; i++) {                // the first second warms up
                if (i == 0) t0 = System.nanoTime();
                for (int k = 0; k < x.length; k++) x[k] = (float) (r.nextGaussian() * 0.03);
                e.accept(x, (i + 10) * 100L);
            }
            return (System.nanoTime() - t0) / 1e9 / (blocks * 0.1);
        } finally {
            e.close();
        }
    }

    @Override protected void onDestroy() {
        open = false;
        if (server != null) server.stop();
        super.onDestroy();
    }
}
