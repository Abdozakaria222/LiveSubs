package com.abdo.livesubs;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

import com.abdo.livesubs.ui.CaptionBus;
import com.abdo.livesubs.ui.Kit;

/** Small floating window for firmwares that do not allow drawing over other apps. */
public final class PipActivity extends Activity implements CaptionBus.Listener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView text;
    private final Runnable blank = () -> text.setText("");

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        text = Kit.text(this, "", 20, Color.WHITE, true);
        text.setGravity(Gravity.CENTER);
        text.setBackgroundColor(Color.BLACK);
        int p = Kit.dp(this, 6);
        text.setPadding(p, p, p, p);
        text.setAutoSizeTextTypeUniformWithConfiguration(8, 44, 1, TypedValue.COMPLEX_UNIT_DIP);
        setContentView(text);
        CaptionBus.add(this);
        try {
            enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(235, 100)).build());
        } catch (IllegalStateException | IllegalArgumentException e) {
            Journal.add("picture in picture", e);
            finish();
        }
    }

    private void show(String s, int ms) {
        main.post(() -> {
            text.setText(s);
            main.removeCallbacks(blank);
            if (ms > 0) main.postDelayed(blank, ms);
        });
    }

    @Override public void onCaption(long id, String ar, boolean last) { show(ar, last ? 1500 + ar.length() * 60 : 9000); }

    @Override public void onStatus(String t, int ms) { show(t, ms); }

    @Override public void onClosed() { main.post(this::finish); }

    @Override public void onPictureInPictureModeChanged(boolean in, Configuration c) {
        super.onPictureInPictureModeChanged(in, c);
        if (!in && CaptionService.mode == CaptionService.OFF) finish();
    }

    @Override protected void onDestroy() {
        CaptionBus.remove(this);
        super.onDestroy();
    }
}
