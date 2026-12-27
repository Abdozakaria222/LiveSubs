package com.abdo.livesubs.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import com.abdo.livesubs.Prefs;
import com.abdo.livesubs.core.CaptionBoard;

import java.util.List;

/** Subtitles above whatever is playing. All methods must be called on the main thread. */
public final class OverlayWindow {

    private final Context ctx;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SubtitleView view;
    private final TextView chip;
    private final CaptionBoard board;
    private boolean attached;

    public OverlayWindow(Context c, Prefs p) {
        ctx = c;
        wm = c.getSystemService(WindowManager.class);
        view = new SubtitleView(c, p);
        float d = c.getResources().getDisplayMetrics().density;
        Point size = new Point();
        wm.getDefaultDisplay().getRealSize(size);
        board = new CaptionBoard(Prefs.lineChars(p.font(), size.x / d), 1.0);

        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams((int) (size.x * 0.92f),
                WindowManager.LayoutParams.WRAP_CONTENT, type, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.y = size.y * p.margin() / 100;
        lp.setTitle("LiveSubs");

        chip = new TextView(c);
        chip.setTextColor(Color.WHITE);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        chip.setPadding((int) (14 * d), (int) (7 * d), (int) (14 * d), (int) (7 * d));
        chip.setTextDirection(View.TEXT_DIRECTION_RTL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC10182B);
        bg.setCornerRadius(18 * d);
        chip.setBackground(bg);
        chip.setVisibility(View.GONE);
        WindowManager.LayoutParams cp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, type, flags, PixelFormat.TRANSLUCENT);
        cp.gravity = Gravity.TOP | Gravity.RIGHT;
        cp.x = (int) (size.x * 0.03f);
        cp.y = (int) (size.y * 0.05f);
        cp.setTitle("LiveSubs status");

        try {
            wm.addView(view, lp);
            wm.addView(chip, cp);
            attached = true;
        } catch (RuntimeException e) {              // permission taken away in the meantime
            remove();
        }
    }

    public boolean attached() { return attached; }

    public void partial(long id, String ar) {
        board.partial(id, ar, SystemClock.elapsedRealtime());
        refresh();
    }

    public void done(long id, String ar) {
        board.done(id, ar, SystemClock.elapsedRealtime());
        refresh();
    }

    public void clear() {
        board.clear();
        refresh();
    }

    private final Runnable refresher = this::refresh;

    private void refresh() {
        handler.removeCallbacks(refresher);
        long now = SystemClock.elapsedRealtime();
        List<String> l = board.lines(now);
        view.show(l);
        long next = board.nextChange(now);
        if (next >= 0) handler.postDelayed(refresher, next + 10);
    }

    private final Runnable hideChip = () -> setChip("");

    /** Small note in the corner; {@code ms} 0 keeps it until the next one. */
    public void status(String s, int ms) {
        handler.removeCallbacks(hideChip);
        setChip(s);
        if (ms > 0 && !s.isEmpty()) handler.postDelayed(hideChip, ms);
    }

    private void setChip(String s) {
        chip.setText(s);
        chip.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    public void remove() {
        handler.removeCallbacksAndMessages(null);
        for (View v : new View[]{view, chip}) {
            try { wm.removeView(v); } catch (RuntimeException ignored) { }
        }
        attached = false;
    }
}
