package com.abdo.livesubs.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.BidiFormatter;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.view.View;

import com.abdo.livesubs.Prefs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Draws one or two centred lines the way subtitled film channels do: bold letters with a black outline,
 * sitting on the picture without a box (or on a dark band, if the viewer prefers).
 */
public final class SubtitleView extends View {

    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final BidiFormatter rtl = BidiFormatter.getInstance(new Locale("ar"));
    private List<String> lines = Collections.emptyList();
    private int style;
    private int color = Color.WHITE;
    private float outline;
    private float textPx;

    public SubtitleView(Context c, Prefs p) {
        super(c);
        paint.setTypeface(face(c));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextLocale(new Locale("ar"));
        paint.setStrokeJoin(Paint.Join.ROUND);
        apply(p);
    }

    static Typeface face(Context c) {
        try {
            return Typeface.createFromAsset(c.getAssets(), "fonts/subtitle.ttf");
        } catch (RuntimeException e) {
            return Typeface.create("sans-serif", Typeface.BOLD);
        }
    }

    public void apply(Prefs p) {
        float sp = getResources().getDisplayMetrics().density;      // not the system font scale: TVs set it oddly
        textPx = p.font() * sp;
        paint.setTextSize(textPx);
        outline = Math.max(2f, textPx * 0.13f);
        style = p.style();
        color = p.color() == 1 ? 0xFFFFE14D : Color.WHITE;
        requestLayout();
        invalidate();
    }

    /** @return true when the text on screen has changed */
    public boolean show(List<String> l) {
        if (l.equals(lines)) return false;
        boolean size = l.size() != lines.size();
        lines = new ArrayList<>(l);
        setContentDescription(String.join(" ", lines));
        if (size) requestLayout();
        invalidate();
        return true;
    }

    public List<String> shown() { return lines; }

    private float lineHeight() { return textPx * 1.42f; }

    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        // always room for two lines, so the window never has to move
        setMeasuredDimension(width, (int) Math.ceil(lineHeight() * 2 + outline * 2));
    }

    @Override protected void onDraw(Canvas c) {
        int n = lines.size();
        if (n == 0) return;
        float cx = getWidth() / 2f;
        float room = getWidth() * 0.94f;
        Paint.FontMetrics fm = paint.getFontMetrics();
        float middle = (fm.ascent + fm.descent) / 2;
        for (int i = 0; i < n; i++) {
            String s = rtl.unicodeWrap(lines.get(i), TextDirectionHeuristics.RTL);
            float y = getHeight() - outline - lineHeight() * (n - i) + lineHeight() / 2 - middle;
            paint.setTextSize(textPx);
            float w = paint.measureText(s);
            if (w > room) {                         // one very long word or name
                paint.setTextSize(textPx * room / w);
                w = room;
            }
            if (style == 1) {
                float pad = textPx * 0.4f, top = getHeight() - outline - lineHeight() * (n - i);
                box.set(cx - w / 2 - pad, top, cx + w / 2 + pad, top + lineHeight());
                band.setColor(0xB8000000);
                c.drawRoundRect(box, textPx * 0.14f, textPx * 0.14f, band);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(outline);
                paint.setColor(0xF0000000);
                paint.setShadowLayer(outline * 0.9f, 0, outline * 0.35f, 0xC0000000);
                c.drawText(s, cx, y, paint);
                paint.clearShadowLayer();
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawText(s, cx, y, paint);
        }
    }
}
