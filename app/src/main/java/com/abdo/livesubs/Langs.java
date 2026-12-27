package com.abdo.livesubs;

/** Languages the app can listen to. English ships inside the APK, the others are fetched when first heard. */
public final class Langs {

    public static final class Lang {
        public final String code, name, model;
        public final int megabytes;
        Lang(String code, String name, String model, int megabytes) {
            this.code = code;
            this.name = name;
            this.model = model;
            this.megabytes = megabytes;
        }
        public boolean bundled() { return model == null; }
        public String url() { return "https://alphacephei.com/vosk/models/" + model + ".zip"; }
    }

    public static final Lang[] ALL = {
            new Lang("en", "الإنجليزية", null, 0),
            new Lang("tr", "التركية", "vosk-model-small-tr-0.3", 35),
            new Lang("hi", "الهندية", "vosk-model-small-hi-0.22", 42),
            new Lang("ko", "الكورية", "vosk-model-small-ko-0.22", 82),
            new Lang("es", "الإسبانية", "vosk-model-small-es-0.42", 39),
            new Lang("fr", "الفرنسية", "vosk-model-small-fr-0.22", 41),
            new Lang("de", "الألمانية", "vosk-model-small-de-0.15", 45),
            new Lang("it", "الإيطالية", "vosk-model-small-it-0.22", 48),
            new Lang("pt", "البرتغالية", "vosk-model-small-pt-0.3", 31),
            new Lang("ru", "الروسية", "vosk-model-small-ru-0.22", 45),
            new Lang("ja", "اليابانية", "vosk-model-small-ja-0.22", 48),
            new Lang("zh", "الصينية", "vosk-model-small-cn-0.22", 42),
            new Lang("fa", "الفارسية", "vosk-model-small-fa-0.42", 53),
    };

    private Langs() { }

    public static Lang find(String code) {
        for (Lang l : ALL) if (l.code.equals(code)) return l;
        return null;
    }

    /** Arabic name of any language the detector may report. */
    public static String name(String code) {
        Lang l = find(code);
        if (l != null) return l.name;
        String n = new java.util.Locale(code).getDisplayLanguage(new java.util.Locale("ar"));
        return n.isEmpty() ? code : n;
    }
}
