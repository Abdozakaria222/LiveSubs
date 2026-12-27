package com.abdo.livesubs.capture;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Many satellite boxes are sold with root enabled. When the owner allows it, the app can grant itself the
 * permissions whose screens are missing on such firmware, and reach sound that ordinary apps may not record.
 * Never used unless the viewer pressed the button for it.
 */
public final class Root {

    private Root() { }

    /** Is there a su program at all? Does not ask the owner for anything. */
    public static boolean present() {
        for (String p : new String[]{"/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
                "/vendor/bin/su", "/system_ext/bin/su", "/odm/bin/su", "/product/bin/su", "/debug_ramdisk/su"}) {
            if (new java.io.File(p).exists()) return true;
        }
        String path = System.getenv("PATH");
        if (path != null) for (String d : path.split(":")) if (new java.io.File(d, "su").exists()) return true;
        return false;
    }

    /** Starts a root shell that reads commands from its input. */
    static Process shell() throws IOException { return new ProcessBuilder("su").start(); }

    /** Runs a script as root and returns its output, or null when root was refused. */
    public static String run(String script, int timeoutSec) {
        Process p = null;
        try {
            p = new ProcessBuilder("su").redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            final Process proc = p;
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (out) { out.append(line).append('\n'); }
                    }
                } catch (IOException ignored) { }
            }, "root-out");
            reader.start();
            try (OutputStream in = p.getOutputStream()) {
                in.write((script + "\nexit\n").getBytes(StandardCharsets.UTF_8));
            }
            boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            reader.join(500);
            synchronized (out) {
                if (!done && out.length() == 0) return null;
                return out.toString();
            }
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }

    /** Grants everything the app needs in one go. @return null when it worked, or the reason in Arabic */
    public static String grant(Context c) {
        String pkg = c.getPackageName();
        String out = run("id\n"
                + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow\n"
                + "appops set " + pkg + " PROJECT_MEDIA allow\n"
                + "pm grant " + pkg + " android.permission.RECORD_AUDIO\n"
                + "pm grant " + pkg + " android.permission.POST_NOTIFICATIONS 2>/dev/null\n"
                + "echo granted", 20);
        if (out == null || !out.contains("uid=0")) return "لم يُسمح للتطبيق باستخدام صلاحية الروت";
        boolean audio = c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean overlay = android.provider.Settings.canDrawOverlays(c);
        return audio && overlay ? null : "مُنحت صلاحية الروت لكن النظام لم يقبل كل الأذونات";
    }
}
