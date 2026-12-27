package com.abdo.livesubs;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.abdo.livesubs.core.Playlist;
import com.abdo.livesubs.ui.Kit;

import java.util.List;

/** Enter a stream or playlist address, or pick a file, for the player whose subtitles are never late. */
public final class OpenActivity extends Activity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private EditText url;
    private TextView message;
    private LinearLayout channels;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        LinearLayout page = Kit.column(this);
        int side = Kit.dp(this, getResources().getConfiguration().screenWidthDp < 600 ? 20 : 48);
        page.setPadding(side, Kit.dp(this, 30), side, Kit.dp(this, 30));
        page.addView(Kit.text(this, "مشغّل بلا تأخير", 26, Kit.TEXT, true));
        page.addView(Kit.text(this, "تتأخر الصورة بضع ثوانٍ عن البث، فتكون ترجمة كل جملة جاهزة قبل نطقها. "
                + "يمكنك أيضًا اختيار «مترجم القنوات» كمشغّل خارجي من أي تطبيق IPTV.", 16, Kit.SOFT, false), Kit.full(this, 8));

        url = new EditText(this);
        url.setHint("رابط قناة أو قائمة M3U");
        url.setText(prefs.lastUrl());
        url.setTextColor(Kit.TEXT);
        url.setHintTextColor(Kit.SOFT);
        url.setSingleLine(true);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setImeOptions(EditorInfo.IME_ACTION_GO);
        url.setTextDirection(android.view.View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        url.setOnEditorActionListener((v, a, e) -> { open(); return true; });
        page.addView(url, Kit.full(this, 18));

        LinearLayout row = Kit.row(this);
        row.addView(new Kit.Card(this, "تشغيل", "", true, this::open), Kit.share(this, 1, 0));
        row.addView(new Kit.Card(this, "لصق رابط", "", false, this::paste), Kit.share(this, 1, 12));
        row.addView(new Kit.Card(this, "فتح ملف", "", false, this::file), Kit.share(this, 1, 12));
        page.addView(row, Kit.full(this, 12));
        message = Kit.text(this, "", 16, Kit.AMBER, false);
        page.addView(message, Kit.full(this, 14));
        channels = Kit.column(this);
        page.addView(channels, Kit.full(this, 0));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Kit.INK);
        scroll.addView(page);
        setContentView(scroll);
    }

    private void paste() {
        ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
        if (c != null && c.getItemCount() > 0) url.setText(c.getItemAt(0).coerceToText(this).toString().trim());
    }

    private void file() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 1);
        } catch (ActivityNotFoundException e) {
            message.setText("لا يوجد مستعرض ملفات على هذا الجهاز. افتح الفيديو من مدير الملفات واختر «مترجم القنوات»");
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (res == RESULT_OK && d != null && d.getData() != null) play(d.getData(), "");
    }

    private void open() {
        String s = url.getText().toString().trim();
        if (s.isEmpty()) { message.setText("اكتب الرابط أولًا"); return; }
        if (!s.contains("://")) s = "http://" + s;
        prefs.put(Prefs.LAST_URL, s);
        final String address = s;
        if (!Playlist.looksLikePlaylist(address)) { play(Uri.parse(address), ""); return; }
        message.setText("جارٍ فتح القائمة…");
        channels.removeAllViews();
        new Thread(() -> {
            try {
                List<Playlist.Item> items = Playlist.load(address);
                main.post(() -> show(address, items));
            } catch (Exception e) {
                main.post(() -> message.setText("تعذّر فتح القائمة: " + e.getMessage()));
            }
        }).start();
    }

    private void show(String address, List<Playlist.Item> items) {
        if (items.isEmpty()) { play(Uri.parse(address), ""); return; }      // an HLS stream, not a list of channels
        message.setText(items.size() + " قناة" + (items.size() > 300 ? "، أعرض أول 300" : ""));
        for (Playlist.Item i : items.subList(0, Math.min(300, items.size()))) {
            channels.addView(new Kit.Card(this, i.name, i.group, false, () -> play(Uri.parse(i.url), i.name)), Kit.full(this, 8));
        }
        channels.getChildAt(0).requestFocus();
    }

    private void play(Uri u, String name) {
        Intent i = new Intent(this, PlayerActivity.class).setAction(Intent.ACTION_VIEW).setData(u).putExtra(Intent.EXTRA_TITLE, name);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }
}
