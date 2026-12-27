package com.abdo.livesubs;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.abdo.livesubs.capture.Root;
import com.abdo.livesubs.capture.SourcePicker;
import com.abdo.livesubs.engine.LiveEngine;
import com.abdo.livesubs.ui.CaptionBus;
import com.abdo.livesubs.ui.Kit;

import java.util.ArrayList;
import java.util.List;

/** Home screen: one big button, and everything it needs is asked for in order when it is pressed. */
public final class MainActivity extends Activity implements CaptionBus.Listener {

    private static final int REQ_PERMISSIONS = 1, REQ_PROJECTION = 2, REQ_OVERLAY = 3;
    /** The satellite TV app of T21 PRO MAX receivers. */
    static final String T21_CHANNELS = "com.tiartoptv.dvb";
    static final String START_NOW = "start_now";

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private Kit.Card start, root;
    private TextView message;
    private boolean starting;
    private boolean overlayAsked;

    /** Some receivers are built from telephone firmware and claim to be one. Their picture is never upright, though. */
    static boolean isPhone(Context c) {
        PackageManager m = c.getPackageManager();
        Display.Mode d = c.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getMode();
        return m.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) && !m.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                && d.getPhysicalWidth() < d.getPhysicalHeight() && !DeviceReport.installed(c, T21_CHANNELS);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        boolean phone = isPhone(this);
        boolean narrow = getResources().getConfiguration().screenWidthDp < 600;

        LinearLayout page = Kit.column(this);
        int side = Kit.dp(this, narrow ? 20 : 48), top = Kit.dp(this, narrow ? 28 : 30);
        page.setPadding(side, top, side, top);

        page.addView(Kit.text(this, getString(R.string.app_name), 30, Kit.TEXT, true));
        TextView sub = Kit.text(this, "يستمع إلى القناة، ويكتب ترجمتها العربية أسفل الشاشة", 16, Kit.SOFT, false);
        page.addView(sub, Kit.full(this, 6));

        start = new Kit.Card(this, "", "", !phone, this::toggle);
        Kit.Card listen = new Kit.Card(this, "الهاتف كميكروفون",
                phone ? "ضع هاتفك قرب التلفزيون، وتظهر الترجمة على شاشة الريسيفر"
                        : "إن لم يسمح الريسيفر بالتقاط الصوت: ثبّت التطبيق على هاتفك أيضًا",
                phone, () -> startActivity(new Intent(this, ListenActivity.class)));
        Kit.Card player = new Kit.Card(this, "مشغّل بلا تأخير",
                "لروابط IPTV والملفات: تظهر الترجمة مع الكلام تمامًا", false,
                () -> startActivity(new Intent(this, OpenActivity.class)));
        Kit.Card settings = new Kit.Card(this, "الإعدادات", "اللغة وحجم الخط ومكان الترجمة", false,
                () -> startActivity(new Intent(this, SettingsActivity.class)));
        Kit.Card check = new Kit.Card(this, "فحص الجهاز", "اختبار طرق التقاط الصوت على هذا الجهاز", false,
                () -> startActivity(new Intent(this, CheckActivity.class)));
        root = new Kit.Card(this, "منح الصلاحيات بالروت", "", false, this::grantByRoot);

        page.addView(phone ? listen : start, Kit.full(this, 22));
        List<View> second = new ArrayList<>();
        second.add(phone ? start : listen);
        second.add(player);
        grid(page, second, narrow);
        List<View> third = new ArrayList<>();
        third.add(settings);
        third.add(check);
        if (Root.present()) third.add(root);
        grid(page, third, narrow);

        message = Kit.text(this, "", 16, Kit.AMBER, false);
        page.addView(message, Kit.full(this, 18));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Kit.INK);
        scroll.addView(page);
        setContentView(scroll);
        (phone ? listen : start).requestFocus();
        if (b == null && getIntent().getBooleanExtra(START_NOW, false) && CaptionService.mode == CaptionService.OFF) toggle();
    }

    /** The on/off icon was pressed while this page is still open behind the channel. */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (i.getBooleanExtra(START_NOW, false) && CaptionService.mode == CaptionService.OFF) toggle();
    }

    private void grid(LinearLayout page, List<View> cards, boolean narrow) {
        if (narrow) {
            for (View v : cards) page.addView(v, Kit.full(this, 12));
            return;
        }
        LinearLayout row = Kit.row(this);
        for (int i = 0; i < cards.size(); i++) row.addView(cards.get(i), Kit.share(this, 1, i == 0 ? 0 : 14));
        page.addView(row, Kit.full(this, 14));
    }

    @Override protected void onResume() {
        super.onResume();
        CaptionBus.add(this);
        refresh();
        if (starting) next();
    }

    @Override protected void onPause() {
        CaptionBus.remove(this);
        super.onPause();
    }

    private void refresh() {
        boolean on = CaptionService.mode == CaptionService.LIVE || CaptionService.mode == CaptionService.SCREEN;
        if (on) {
            String s = CaptionService.sourceLabel;
            start.set("أوقف الترجمة", s.isEmpty() ? "تعمل الآن" : "تعمل الآن عبر " + s);
        } else {
            start.set("ابدأ الترجمة على القناة", "تعمل فوق أي تطبيق، ثم تعود إلى القناة تلقائيًا");
        }
        boolean granted = getSharedPreferences(Prefs.FILE, MODE_PRIVATE).getBoolean("root", false);
        root.set("منح الصلاحيات بالروت", granted ? "مفعّل" : "لريسيفرات الدش: يلتقط صوت القنوات التي لا تسمح بذلك عادةً");
    }

    // ------------------------------------------------------------------ start

    private void toggle() {
        if (CaptionService.mode != CaptionService.OFF) {
            CaptionService.stop(this);
            main.postDelayed(this::refresh, 300);
            return;
        }
        starting = true;
        overlayAsked = false;
        next();
    }

    /** Asks for whatever is still missing, one thing at a time, and then starts. */
    private void next() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            List<String> ask = new ArrayList<>();
            ask.add(Manifest.permission.RECORD_AUDIO);
            if (Build.VERSION.SDK_INT >= 33) ask.add(Manifest.permission.POST_NOTIFICATIONS);
            starting = false;                       // the answer continues
            requestPermissions(ask.toArray(new String[0]), REQ_PERMISSIONS);
            return;
        }
        if (!Settings.canDrawOverlays(this) && !overlayAsked) {
            overlayAsked = true;
            starting = false;
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
            try {
                startActivityForResult(i, REQ_OVERLAY);
                tell("فعّل «العرض فوق التطبيقات» لتظهر الترجمة فوق القناة، ثم ارجع", false);
                return;
            } catch (ActivityNotFoundException e) {
                if (Root.present()) {
                    tell("شاشة هذا الإذن غير موجودة في جهازك. اضغط «منح الصلاحيات بالروت» أولًا", true);
                    root.requestFocus();
                    return;
                }
            }
        }
        starting = false;
        int source = prefs.source();
        boolean wantsDevice = source == SourcePicker.AUTO || source == SourcePicker.DEVICE;
        if (Build.VERSION.SDK_INT >= 29 && wantsDevice) {
            try {
                MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
                // Android 14 and later would first ask for one single app to record
                startActivityForResult(Build.VERSION.SDK_INT < 34 ? m.createScreenCaptureIntent()
                        : m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()), REQ_PROJECTION);
                return;
            } catch (ActivityNotFoundException e) {
                // this firmware lacks the consent screen: the other sources remain
            }
        }
        go(0, null);
    }

    private void go(int code, Intent data) {
        if (!Settings.canDrawOverlays(this)) startActivity(new Intent(this, PipActivity.class));
        CaptionService.startLive(this, code, data);
        main.postDelayed(this::backToChannel, 350);
    }

    /** Returns to what the viewer was watching. */
    private void backToChannel() {
        String app = prefs.channelsApp().isEmpty() ? T21_CHANNELS : prefs.channelsApp();
        Intent i = getPackageManager().getLaunchIntentForPackage(app);
        if (i == null) i = getPackageManager().getLeanbackLaunchIntentForPackage(app);
        if (i != null) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException ignored) { }
        }
        if (!moveTaskToBack(true)) startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req != REQ_PERMISSIONS) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) next();
        else tell("لا يمكن سماع القناة دون إذن الصوت", true);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_OVERLAY) {
            tell("", false);
            next();
        } else if (req == REQ_PROJECTION) {
            if (result == RESULT_OK && data != null) go(result, data);
            else if (Root.present() || com.abdo.livesubs.capture.MicSource.available(this)) go(0, null);
            else tell("يلزم الموافقة على التقاط صوت الجهاز. لا تُحفظ الصورة ولا الصوت في أي مكان", true);
        }
    }

    private void grantByRoot() {
        tell("وافق على طلب الروت الذي سيظهر على الشاشة…", false);
        new Thread(() -> {
            String problem = Root.grant(this);
            boolean ok = problem == null || Settings.canDrawOverlays(this);
            getSharedPreferences(Prefs.FILE, MODE_PRIVATE).edit().putBoolean("root", problem == null || ok).apply();
            main.post(() -> {
                tell(problem == null ? "تم منح كل الصلاحيات. اضغط «ابدأ الترجمة على القناة»" : problem, problem != null);
                refresh();
                if (problem == null) start.requestFocus();
            });
        }).start();
    }

    private void tell(String s, boolean bad) {
        message.setTextColor(bad ? Kit.BAD : Kit.AMBER);
        message.setText(s);
    }

    // ------------------------------------------------------------------ messages from the service

    @Override public void onCaption(long id, String ar, boolean last) { }

    @Override public void onStatus(String t, int ms) { main.post(() -> { tell(t, false); refresh(); }); }

    @Override public void onClosed() { main.post(this::refresh); }

    static String numbers() {
        LiveEngine e = CaptionService.engine;
        if (e == null) return "";
        return String.format(java.util.Locale.US, "rtf=%.2f delay=%dms sentences=%d dropped=%dms lang=%s by=%s err=%s; %s",
                e.rtf, e.lastDelayMs, e.sentences, e.dropped, e.language, e.lastBy, e.error, e.translators());
    }
}
