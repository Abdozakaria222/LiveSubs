package com.abdo.livesubs.engine;

import android.content.Context;
import android.content.res.AssetManager;

import com.abdo.livesubs.BuildConfig;
import com.abdo.livesubs.Langs;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Puts the speech models on disk: unpacks the ones inside the APK, downloads the others once. */
public final class ModelStore {

    public interface Progress { void percent(int p); }

    /** A smaller English model for boxes that cannot keep up with the one inside the APK. */
    private static final String LIGHT = "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06";
    private static final String LIGHT_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" + LIGHT + ".tar.bz2";

    private ModelStore() { }

    private static File root(Context c) { return new File(c.getFilesDir(), "models"); }

    private static File unpackedMark(Context c, String name) {
        return new File(new File(root(c), name), ".ok" + BuildConfig.VERSION_CODE);
    }

    /** False only at the very first start of this version, when {@link #bundled} will take a while. */
    public static boolean unpacked(Context c, String name) { return unpackedMark(c, name).exists(); }

    /** Copies {@code assets/models/<name>} out of the APK. Fast after the first start. */
    public static synchronized File bundled(Context c, String name) throws IOException {
        File dir = new File(root(c), name);
        File ok = unpackedMark(c, name);
        if (ok.exists()) return dir;
        wipe(dir);
        if (!dir.mkdirs()) throw new IOException("mkdir " + dir);
        AssetManager am = c.getAssets();
        String[] files = am.list("models/" + name);
        if (files == null || files.length == 0) throw new IOException("model not in APK: " + name);
        byte[] buf = new byte[1 << 17];
        for (String f : files) {
            try (InputStream in = am.open("models/" + name + "/" + f, AssetManager.ACCESS_STREAMING);
                 OutputStream out = new FileOutputStream(new File(dir, f))) {
                copy(in, out, buf);
            }
        }
        if (!ok.createNewFile()) throw new IOException("cannot finish " + dir);
        return dir;
    }

    public static boolean has(Context c, Langs.Lang l) { return l.bundled() || finished(c, l.model); }

    public static boolean hasLight(Context c) { return finished(c, LIGHT); }

    private static boolean finished(Context c, String model) {
        return new File(new File(root(c), model), ".ok").exists();
    }

    /** Folder with the model of this language; downloads it when it is not there yet. */
    public static synchronized File language(Context c, Langs.Lang l, Progress p) throws IOException {
        return l.bundled() ? bundled(c, l.code) : fetched(c, l.model, l.url(), p);
    }

    public static synchronized File light(Context c, Progress p) throws IOException {
        return fetched(c, LIGHT, LIGHT_URL, p);
    }

    private static File fetched(Context c, String model, String url, Progress p) throws IOException {
        File dir = new File(root(c), model);
        File ok = new File(dir, ".ok");
        if (ok.exists()) return dir;
        if (!root(c).exists() && !root(c).mkdirs()) throw new IOException("mkdir " + root(c));
        File archive = new File(root(c), model + ".part");
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                download(url, archive, p);
                last = null;
                break;
            } catch (IOException e) {               // continue where the connection broke
                last = e;
                try { Thread.sleep(1500L * (attempt + 1)); } catch (InterruptedException i) { throw new IOException(i); }
            }
        }
        if (last != null) throw last;
        wipe(dir);
        try {
            if (!dir.mkdirs()) throw new IOException("mkdir " + dir);
            if (url.endsWith(".zip")) unzip(archive, dir); else untar(archive, dir);
        } catch (IOException e) {
            wipe(dir);
            archive.delete();                        // a damaged archive must not be resumed
            throw e;
        }
        archive.delete();
        if (!ok.createNewFile()) throw new IOException("cannot finish " + dir);
        return dir;
    }

    private static void download(String url, File to, Progress p) throws IOException {
        long have = to.exists() ? to.length() : 0;
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        if (have > 0) h.setRequestProperty("Range", "bytes=" + have + "-");
        try {
            int code = h.getResponseCode();
            if (code == 416) return;                 // already complete
            if (code != 200 && code != 206) throw new IOException("HTTP " + code);
            if (code == 200) have = 0;
            long total = have + Math.max(0, h.getContentLengthLong());
            byte[] buf = new byte[1 << 16];
            int shown = -1;
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(to, have > 0)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    have += n;
                    int pct = total > 0 ? (int) (have * 100 / total) : 0;
                    if (pct != shown && p != null) { shown = pct; p.percent(pct); }
                    if (Thread.interrupted()) throw new IOException("stopped");
                }
            }
            if (total > 0 && have < total) throw new IOException("connection closed early");
        } finally {
            h.disconnect();
        }
    }

    private static void unzip(File zip, File dir) throws IOException {
        int files = 0;
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip), 1 << 16))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) if (save(in, e.getName(), e.isDirectory(), dir)) files++;
        }
        if (files == 0) throw new IOException("empty archive");
    }

    private static void untar(File tar, File dir) throws IOException {
        int files = 0;
        try (TarArchiveInputStream in = new TarArchiveInputStream(new BZip2CompressorInputStream(
                new BufferedInputStream(new FileInputStream(tar), 1 << 16)))) {
            for (TarArchiveEntry e; (e = in.getNextTarEntry()) != null; ) {
                if (e.getName().contains("test_wavs") || !e.isFile()) continue;
                if (save(in, e.getName(), false, dir)) files++;
            }
        }
        if (files == 0) throw new IOException("empty archive");
    }

    /** The archives hold one top folder, which is dropped. */
    private static boolean save(InputStream in, String name, boolean folder, File dir) throws IOException {
        if (name.startsWith("./")) name = name.substring(2);
        int slash = name.indexOf('/');
        if (slash < 0 || slash == name.length() - 1) return false;
        File f = new File(dir, name.substring(slash + 1));
        if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator)) throw new IOException("bad path in archive");
        if (folder) { f.mkdirs(); return false; }
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        try (OutputStream out = new FileOutputStream(f)) { copy(in, out, new byte[1 << 16]); }
        return true;
    }

    private static void copy(InputStream in, OutputStream out, byte[] buf) throws IOException {
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static void wipe(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) wipe(k);
        f.delete();
    }
}
