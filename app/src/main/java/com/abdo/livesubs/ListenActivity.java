package com.abdo.livesubs;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.abdo.livesubs.core.CaptionBoard;
import com.abdo.livesubs.link.LinkClient;
import com.abdo.livesubs.link.LinkServer;
import com.abdo.livesubs.ui.CaptionBus;
import com.abdo.livesubs.ui.Kit;
import com.abdo.livesubs.ui.SubtitleView;

import java.util.Map;

/**
 * The same app on two devices: the phone hears the television and translates, the receiver shows the
 * lines. For boxes that do not let any app near the sound of their satellite channels.
 */
public final class ListenActivity extends Activity implements CaptionBus.Listener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private TextView message;
    private LinearLayout found;
    private Kit.Card action;
    private SubtitleView captions;
    private CaptionBoard board;
    private String pendingHost;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        boolean phone = MainActivity.isPhone(this);
        boolean narrow = getResources().getConfiguration().screenWidthDp < 600;
        LinearLayout page = Kit.column(this);
        int side = Kit.dp(this, narrow ? 20 : 48);
        page.setPadding(side, Kit.dp(this, 30), side, Kit.dp(this, 150));
        page.addView(Kit.text(this, "الهاتف كميكروفون", 26, Kit.TEXT, true));

        String[] steps = phone ? new String[]{
                "افتح «مترجم القنوات» على الريسيفر واختر «الهاتف كميكروفون»",
                "صِل الهاتف بشبكة الواي فاي نفسها",
                "ضع الهاتف قرب سماعة التلفزيون، ثم ابحث عن الريسيفر من هنا"} : new String[]{
                "ثبّت التطبيق نفسه على هاتفك وصِله بالشبكة نفسها",
                "ابدأ الانتظار من الزر أدناه، ثم ارجع إلى القناة",
                "من الهاتف: «الهاتف كميكروفون» ثم اختر هذا الريسيفر"};
        for (int i = 0; i < steps.length; i++) {
            page.addView(Kit.text(this, (i + 1) + ".  " + steps[i], 16, Kit.SOFT, false), Kit.full(this, i == 0 ? 14 : 8));
        }

        action = new Kit.Card(this, "", "", true, phone ? this::search : this::wait_);
        page.addView(action, Kit.full(this, 20));
        found = Kit.column(this);
        page.addView(found, Kit.full(this, 4));
        if (phone) {
            page.addView(new Kit.Card(this, "على هذا الهاتف فقط", "اعرض الترجمة هنا دون ريسيفر", false, () -> listen("")), Kit.full(this, 12));
            address(page);
        }
        message = Kit.text(this, "", 16, Kit.AMBER, false);
        page.addView(message, Kit.full(this, 16));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        FrameLayout all = new FrameLayout(this);
        all.setBackgroundColor(Kit.INK);
        all.addView(scroll);
        if (phone) {
            captions = new SubtitleView(this, prefs);
            float w = getResources().getConfiguration().screenWidthDp;
            board = new CaptionBoard(Prefs.lineChars(prefs.font(), w * 1.35f), 1);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            p.bottomMargin = Kit.dp(this, 26);
            all.addView(captions, p);
        }
        setContentView(all);
        action.requestFocus();
        refresh();
    }

    private void address(LinearLayout page) {
        EditText ip = new EditText(this);
        ip.setHint("أو اكتب عنوان الريسيفر، مثل 192.168.1.5");
        ip.setText(prefs.peer());
        ip.setTextColor(Kit.TEXT);
        ip.setHintTextColor(Kit.SOFT);
        ip.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        ip.setSingleLine(true);
        ip.setTextDirection(android.view.View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        ip.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        ip.setOnEditorActionListener((v, a, e) -> {
            String h = v.getText().toString().trim();
            if (!h.isEmpty()) listen(h);
            return false;
        });
        page.addView(ip, Kit.full(this, 14));
    }

    private void refresh() {
        boolean on = CaptionService.mode == CaptionService.LISTEN || CaptionService.mode == CaptionService.SCREEN;
        boolean phone = MainActivity.isPhone(this);
        if (on) action.set("إيقاف", phone ? "الهاتف يستمع الآن" : "الريسيفر ينتظر الهاتف");
        else action.set(phone ? "ابحث عن الريسيفر" : "انتظر الهاتف", "");
    }

    private boolean stopped() {
        if (CaptionService.mode != CaptionService.LISTEN && CaptionService.mode != CaptionService.SCREEN) return false;
        CaptionService.stop(this);
        main.postDelayed(this::refresh, 300);
        return true;
    }

    // ------------------------------------------------------------------ receiver

    private void wait_() {
        if (stopped()) return;
        if (!Settings.canDrawOverlays(this)) startActivity(new android.content.Intent(this, PipActivity.class));
        CaptionService.startScreen(this);
        String a = LinkClient.myAddress();
        say(a == null ? "الريسيفر غير متصل بالشبكة" : "عنوان هذا الريسيفر " + a + "، ارجع الآن إلى القناة");
        main.postDelayed(this::refresh, 400);
    }

    // ------------------------------------------------------------------ phone

    private void search() {
        if (stopped()) return;
        say("أبحث في الشبكة…");
        found.removeAllViews();
        new Thread(() -> {
            Map<String, String> m = LinkClient.find(LinkServer.PORT, 3500);
            main.post(() -> {
                if (m.isEmpty()) {
                    say("لم أجد ريسيفرًا. تأكد أن الريسيفر في وضع الانتظار، أو اكتب عنوانه أدناه");
                    return;
                }
                say("");
                if (m.size() == 1) { listen(m.keySet().iterator().next()); return; }
                for (Map.Entry<String, String> e : m.entrySet()) {
                    found.addView(new Kit.Card(this, e.getValue(), e.getKey(), false, () -> listen(e.getKey())), Kit.full(this, 10));
                }
            });
        }).start();
    }

    private void listen(String host) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingHost = host;
            requestPermissions(Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        if (!host.isEmpty()) prefs.put(Prefs.PEER, host);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
        action.requestFocus();
        found.removeAllViews();
        CaptionService.startListen(this, host);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say(host.isEmpty() ? "يستمع الآن…" : "أتصل بالريسيفر " + host + "…");
        main.postDelayed(this::refresh, 400);
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && pendingHost != null) {
            listen(pendingHost);
        } else {
            say("يحتاج الهاتف إلى إذن الميكروفون ليسمع التلفزيون");
        }
        pendingHost = null;
    }

    private void say(String s) { message.setText(s); }

    @Override protected void onResume() {
        super.onResume();
        CaptionBus.add(this);
        refresh();
    }

    @Override protected void onPause() {
        CaptionBus.remove(this);
        super.onPause();
    }

    private final Runnable tick = this::drawCaptions;

    private void drawCaptions() {
        main.removeCallbacks(tick);
        long now = SystemClock.elapsedRealtime();
        captions.show(board.lines(now));
        long next = board.nextChange(now);
        if (next >= 0) main.postDelayed(tick, next + 10);
    }

    @Override public void onCaption(long id, String ar, boolean last) {
        main.post(() -> {
            if (captions == null) return;
            long now = SystemClock.elapsedRealtime();
            if (last) board.done(id, ar, now); else board.partial(id, ar, now);
            drawCaptions();
        });
    }

    @Override public void onStatus(String t, int ms) {
        main.post(() -> {
            say(t);
            if (ms > 0) main.postDelayed(() -> { if (t.contentEquals(message.getText())) say(""); }, ms);
        });
    }

    @Override public void onClosed() {
        main.post(() -> {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            refresh();
        });
    }
}
