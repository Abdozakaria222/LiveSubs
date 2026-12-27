package com.abdo.livesubs;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import com.abdo.livesubs.core.ArabicText;
import com.abdo.livesubs.ui.Kit;
import com.abdo.livesubs.ui.SubtitleView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Every row changes with OK or left/right, and the sample picture shows the result at once. */
public final class SettingsActivity extends Activity {

    private static final String SAMPLE = "أخبرتك أن هذا الطريق خطر، لكنك لم تستمع إليّ";
    private Prefs prefs;
    private SubtitleView sample;
    private FrameLayout screen;

    private interface Getter { int index(); }
    private interface Setter { void set(int index); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        boolean narrow = getResources().getConfiguration().screenWidthDp < 600;

        LinearLayout list = Kit.column(this);
        list.setPadding(Kit.dp(this, 4), 0, Kit.dp(this, 4), Kit.dp(this, 24));
        list.addView(Kit.text(this, "الإعدادات", 26, Kit.TEXT, true));

        String[] codes = new String[Langs.ALL.length + 1], names = new String[codes.length];
        codes[0] = "auto";
        names[0] = "تلقائي";
        for (int i = 0; i < Langs.ALL.length; i++) { codes[i + 1] = Langs.ALL[i].code; names[i + 1] = Langs.ALL[i].name; }
        View first = choice(list, "لغة القناة", "التلقائي يكتشف اللغة من الصوت", names,
                () -> indexOf(codes, prefs.lang()), i -> prefs.put(Prefs.LANG, codes[i]));
        choice(list, "الترجمة", "جوجل أدق، وإذا انقطع الإنترنت يكمل الجهاز وحده", new String[]{"جوجل عبر الإنترنت", "على الجهاز فقط"},
                () -> prefs.online() ? 0 : 1, i -> prefs.put(Prefs.ONLINE, i == 0));
        numbers(list, "حجم الخط", "", Prefs.FONT, new int[]{20, 23, 27, 31, 36, 42},
                new String[]{"صغير جدًا", "صغير", "متوسط", "كبير", "كبير جدًا", "ضخم"}, prefs::font);
        numbers(list, "ارتفاع الترجمة", "المسافة من أسفل الشاشة", Prefs.MARGIN, new int[]{2, 5, 7, 11, 16, 24, 70},
                new String[]{"أسفل تمامًا", "منخفض", "معتاد", "مرتفع", "أعلى", "فوق ترجمة القناة", "أعلى الشاشة"}, prefs::margin);
        numbers(list, "شكل الترجمة", "", Prefs.STYLE, new int[]{0, 1}, new String[]{"حدود سوداء", "شريط داكن"}, prefs::style);
        numbers(list, "لون الترجمة", "", Prefs.COLOR, new int[]{0, 1}, new String[]{"أبيض", "أصفر"}, prefs::color);
        choice(list, "متى تظهر", "أثناء الكلام أسرع، وبعد الجملة أهدأ للعين", new String[]{"أثناء الكلام", "بعد اكتمال الجملة"},
                () -> prefs.live() ? 0 : 1, i -> prefs.put(Prefs.LIVE, i == 0));
        numbers(list, "مصدر الصوت", "التلقائي يجرّب كل الطرق", Prefs.SOURCE, new int[]{0, 1, 2, 3},
                new String[]{"تلقائي", "صوت الجهاز", "روت", "الميكروفون"}, prefs::source);
        choice(list, "محرّك الإنجليزية", "الخفيف للأجهزة البطيئة، ويُنزَّل مرة واحدة", new String[]{"الدقيق", "الخفيف"},
                () -> prefs.light() ? 1 : 0, i -> prefs.put(Prefs.LIGHT, i == 1));
        numbers(list, "سبق المشغّل", "كم ثانية تتأخر الصورة لتلحق بها الترجمة", Prefs.DELAY, new int[]{4, 6, 8, 10},
                new String[]{"4 ثوانٍ", "6 ثوانٍ", "8 ثوانٍ", "10 ثوانٍ"}, prefs::delay);
        channelsApp(list);
        list.addView(Kit.text(this, "الترجمة عبر الإنترنت من Google Translate، وعلى الجهاز من Firefox Translations وML Kit. "
                + "التراخيص: github.com/Abdozakaria222/LiveSubs", 13, Kit.SOFT, false), Kit.full(this, 16));

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.addView(list);

        screen = new FrameLayout(this);
        screen.addView(new Scene(this), new FrameLayout.LayoutParams(-1, -1));
        sample = new SubtitleView(this, prefs);
        screen.addView(sample, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        screen.addOnLayoutChangeListener((v, l, t, r, bo, ol, ot, or, ob) -> { if (bo - t != ob - ot) v.post(this::preview); });

        LinearLayout page = narrow ? Kit.column(this) : Kit.row(this);
        page.setBackgroundColor(Kit.INK);
        int pad = Kit.dp(this, narrow ? 18 : 36);
        page.setPadding(pad, pad, pad, narrow ? 0 : pad);
        if (narrow) {
            page.addView(screen, new LinearLayout.LayoutParams(-1, Kit.dp(this, 190)));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, 0, 1);
            p.topMargin = Kit.dp(this, 14);
            page.addView(scroll, p);
        } else {
            page.addView(scroll, new LinearLayout.LayoutParams(0, -1, 46));
            // a 16:9 picture, as large as the space allows
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Kit.dp(this, 0), 54);
            p.setMarginStart(Kit.dp(this, 28));
            int w = (int) ((getResources().getConfiguration().screenWidthDp - 72) * 0.54f - 28);
            p.height = Kit.dp(this, w * 9 / 16f);
            page.addView(screen, p);
        }
        setContentView(page);
        first.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        screen.post(this::preview);
    }

    /** The sample picture is a scaled-down television, so the letters are scaled the same way. */
    private void preview() {
        if (screen.getWidth() == 0) return;
        float tv = Math.max(getResources().getConfiguration().screenWidthDp, getResources().getConfiguration().screenHeightDp);
        float scale = screen.getWidth() / (float) Kit.dp(this, tv);
        sample.apply(prefs);
        int full = Kit.dp(this, tv * 0.92f);
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) sample.getLayoutParams();
        p.width = full;
        p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        sample.setLayoutParams(p);
        sample.setPivotX(full / 2f);
        sample.post(() -> {
            sample.setPivotY(sample.getHeight());
            sample.setScaleX(scale);
            sample.setScaleY(scale);
            sample.setTranslationY(-screen.getHeight() * prefs.margin() / 100f);
        });
        sample.show(ArabicText.pages(SAMPLE, Prefs.lineChars(prefs.font(), tv)).get(0));
    }

    private static int indexOf(String[] a, String s) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(s)) return i;
        return 0;
    }

    private void numbers(LinearLayout list, String name, String hint, String key, int[] v, String[] labels, Getter now) {
        choice(list, name, hint, labels, () -> {
            int cur = now.index(), best = 0;
            for (int i = 0; i < v.length; i++) if (Math.abs(v[i] - cur) < Math.abs(v[best] - cur)) best = i;
            return best;
        }, i -> prefs.put(key, v[i]));
    }

    private View choice(LinearLayout list, String name, String hint, String[] labels, Getter get, Setter set) {
        Kit.Choice c = new Kit.Choice(this, name, hint);
        c.value(labels[get.index()]);
        java.util.function.IntConsumer move = d -> {
            int i = (get.index() + d + labels.length) % labels.length;
            set.set(i);
            c.value(labels[i]);
            preview();
        };
        c.setOnClickListener(v -> move.accept(1));
        c.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            if (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT) { move.accept(1); return true; }
            if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) { move.accept(-1); return true; }
            return false;
        });
        list.addView(c, Kit.full(this, 9));
        return c;
    }

    /** Which app to return to after pressing start. */
    private void channelsApp(LinearLayout list) {
        Map<String, String> apps = new LinkedHashMap<>();
        apps.put("", "آخر تطبيق مفتوح");
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo r : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                String p = r.activityInfo.packageName;
                if (!p.equals(getPackageName())) apps.put(p, r.loadLabel(getPackageManager()).toString());
            }
        }
        List<String> keys = new ArrayList<>(apps.keySet());
        List<String> labels = new ArrayList<>(apps.values());
        if (apps.containsKey(MainActivity.T21_CHANNELS)) labels.set(0, "قنوات الدش");
        choice(list, "التطبيق بعد البدء", "يُفتح تلقائيًا عند بدء الترجمة", labels.toArray(new String[0]),
                () -> Math.max(0, keys.indexOf(prefs.channelsApp())), i -> prefs.put(Prefs.CHANNELS_APP, keys.get(i)));
    }

    /** An evening street, drawn with a few gradients: light and dark areas to judge the letters on. */
    private static final class Scene extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Scene(Activity a) { super(a); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setShader(new LinearGradient(0, 0, 0, h, new int[]{0xFF31466B, 0xFF9A6E63, 0xFF241C2B}, new float[]{0, .62f, 1}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(new RadialGradient(w * .7f, h * .5f, w * .3f, 0xCCFFE2B0, 0x00FFE2B0, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            float[][] houses = {{0, .3f, .16f}, {.14f, .42f, .13f}, {.26f, .22f, .15f}, {.4f, .5f, .12f}, {.8f, .36f, .2f}};
            for (float[] r : houses) {
                p.setColor(0xFF1B1826);
                c.drawRect(w * r[0], h * r[1], w * (r[0] + r[2]), h, p);
                p.setColor(0x99FFD98A);
                for (float y = r[1] + .06f; y < .8f; y += .1f) for (float x = r[0] + .02f; x < r[0] + r[2] - .02f; x += .035f)
                    if (((int) (x * 97 + y * 131)) % 3 == 0) c.drawRect(w * x, h * y, w * (x + .015f), h * (y + .045f), p);
            }
            p.setColor(0xFF15121D);
            c.drawRect(0, h * .86f, w, h, p);
        }
    }
}
