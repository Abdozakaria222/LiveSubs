package com.abdo.livesubs;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.provider.Settings;

import com.abdo.livesubs.capture.Root;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

/**
 * Facts about the box that decide how its sound can be reached. Shown on screen and offered as a file to
 * a computer in the same home; the app never sends it anywhere by itself.
 */
public final class DeviceReport {

    private DeviceReport() { }

    /** Can this firmware show the "record what is playing" question at all? */
    static boolean hasProjectionScreen(Context c) {
        if (Build.VERSION.SDK_INT < 29) return false;
        Intent i = c.getSystemService(MediaProjectionManager.class).createScreenCaptureIntent();
        ResolveInfo r = c.getPackageManager().resolveActivity(i, 0);
        return r != null;
    }

    static String full(Context c) {
        StringBuilder s = new StringBuilder();
        s.append("LiveSubs ").append(BuildConfig.VERSION_NAME).append('\n');
        s.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append(") board=")
                .append(Build.BOARD).append(" hardware=").append(Build.HARDWARE).append('\n');
        s.append("Android ").append(Build.VERSION.RELEASE).append(" SDK ").append(Build.VERSION.SDK_INT)
                .append("  build ").append(Build.DISPLAY).append('\n');
        s.append("ABIs ").append(String.join(", ", Build.SUPPORTED_ABIS)).append("  cores ")
                .append(Runtime.getRuntime().availableProcessors()).append("  max ").append(maxClock()).append('\n');
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(mi);
        s.append("RAM ").append(mi.totalMem >> 20).append(" MB, free ").append(mi.availMem >> 20).append(" MB\n");
        s.append("root program: ").append(Root.present()).append("   overlay allowed: ").append(Settings.canDrawOverlays(c))
                .append("   projection screen: ").append(hasProjectionScreen(c)).append('\n');
        s.append("root in use: ").append(c.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE).getBoolean("root", false)).append('\n');
        PackageInfo web = android.webkit.WebView.getCurrentWebViewPackage();
        s.append("web view: ").append(web == null ? "none" : web.packageName + " " + web.versionName).append('\n');
        s.append("engine: ").append(MainActivity.numbers()).append("\n\n");

        s.append("== audio inputs and outputs ==\n");
        AudioManager am = c.getSystemService(AudioManager.class);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_ALL)) {
            s.append(d.isSource() ? "in  " : "out ").append("type ").append(d.getType()).append("  ").append(d.getProductName()).append('\n');
        }
        s.append("\n== television apps ==\n");
        for (PackageInfo p : c.getPackageManager().getInstalledPackages(0)) {
            String n = p.packageName;
            if (!n.matches("(?i).*(dvb|dtv|\\.tv|iptv|sat|tuner|channel|live|webview|gms|speech|tts).*")) continue;
            s.append(n).append("  ").append(p.versionName).append("  target ")
                    .append(p.applicationInfo == null ? "?" : p.applicationInfo.targetSdkVersion).append('\n');
        }
        s.append("\n== journal ==\n").append(Journal.dump()).append('\n');

        String deep = "echo '-- sound cards'; cat /proc/asound/cards /proc/asound/pcm 2>&1\n"
                + "echo '-- devices'; ls -l /dev/snd /dev/dvb* 2>/dev/null; ls /dev | grep -iE 'dvb|demux|audio|snd|adsp|^ao|^ai|gk|hi_|tuner|avplay' | head -60\n"
                + "echo '-- vendor status'; for d in /proc/msp /proc/gk /proc/goke /proc/hisi /proc/media-mem; do [ -e $d ] && ls $d | head -80; done\n"
                + "echo '-- capture tools'; ls /system/bin/tiny* /vendor/bin/tiny* 2>/dev/null\n"
                + "echo '-- audio policy'; ls /vendor/etc/*audio* /system/etc/*audio* /odm/etc/*audio* 2>/dev/null; "
                + "grep -ihE 'module name|r_submix|remote' /vendor/etc/audio_policy_configuration.xml 2>/dev/null | head -40\n"
                + "echo '-- audio libraries'; ls /vendor/lib*/hw /system/lib*/hw 2>/dev/null | grep -i audio | sort -u\n";
        boolean root = c.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE).getBoolean("root", false);
        if (root) {
            deep += "echo '-- vendor audio status'; for f in $(ls -d /proc/msp/*snd* /proc/msp/*sound* /proc/msp/*adec* /proc/msp/*avplay* /proc/msp/ao* 2>/dev/null | head -12); do echo \"## $f\"; head -c 1500 $f; done\n"
                    + "echo '-- active players'; dumpsys audio 2>/dev/null | grep -iE 'AudioPlaybackConfiguration' | head -20\n"
                    + "echo '-- mixer threads'; dumpsys media.audio_flinger 2>/dev/null | grep -E 'Output thread|Standby|Active|sample rate|HAL format|Usage' | head -80\n"
                    + "echo '-- policy mixes and inputs'; dumpsys media.audio_policy 2>/dev/null | grep -iE 'submix|tuner|echo|mix|module' | head -60\n"
                    + "echo '-- listening ports'; (ss -ltnp 2>/dev/null || netstat -ltnp 2>/dev/null) | head -30\n"
                    + "echo '-- tv processes'; ps -A -o PID,USER,NAME 2>/dev/null | grep -iE 'dvb|dtv|tiar|gk|hisi|media|audio' | head -40\n"
                    + "echo '-- channel app libraries'; ls /data/app/*/" + MainActivity.T21_CHANNELS + "*/lib/* 2>/dev/null | head -40\n";
        }
        s.append("\n== system ==\n").append(root ? Root.run(deep, 25) : plain(deep)).append('\n');
        return s.toString();
    }

    private static String plain(String script) {
        try {
            Process p = new ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start();
            StringBuilder b = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String l;
                while ((l = r.readLine()) != null && b.length() < 40_000) b.append(l).append('\n');
            }
            return b.toString();
        } catch (IOException e) {
            return e.toString();
        }
    }

    static String maxClock() {
        long max = 0;
        for (int i = 0; i < 16; i++) {
            File f = new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
            try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                max = Math.max(max, Long.parseLong(r.readLine().trim()));
            } catch (IOException | RuntimeException e) {
                break;
            }
        }
        return max < 100_000 ? "?" : String.format(java.util.Locale.US, "%.2f GHz", max / 1e6);
    }

    static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
