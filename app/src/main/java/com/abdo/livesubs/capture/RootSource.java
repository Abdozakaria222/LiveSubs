package com.abdo.livesubs.capture;

import android.content.Context;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Sound recorded by a small helper that runs as root (see {@link RootRecorder}). Satellite apps are usually
 * built for old Android versions, whose sound the normal playback capture does not include; this one does.
 * It can also open the loopback inputs some firmwares offer.
 */
final class RootSource implements AudioSource {

    private final Context ctx;
    private final String mode;
    private final String label;
    private volatile boolean running;
    private Process process;

    /** @param mode argument for the helper: "mix" or the number of an audio source */
    RootSource(Context c, String mode, String label) {
        ctx = c;
        this.mode = mode;
        this.label = label;
    }

    @Override public String label() { return label; }

    @Override public double threshold() { return 0.0012; }

    @Override public void start(Out out) throws IOException {
        process = Root.shell();
        running = true;
        String cmd = "export CLASSPATH=" + ctx.getPackageCodePath() + "\n"
                + "exec app_process /system/bin " + RootRecorder.class.getName() + " " + mode + "\n";
        OutputStream in = process.getOutputStream();
        in.write(cmd.getBytes(StandardCharsets.UTF_8));
        in.flush();
        final Process p = process;
        new Thread(() -> loop(p, out), "capture-root").start();
        // the helper prints its reasons on the error stream; keep it drained
        new Thread(() -> {
            byte[] b = new byte[1024];
            try { while (p.getErrorStream().read(b) > 0) { } } catch (IOException ignored) { }
        }, "capture-root-log").start();
    }

    private void loop(Process p, Out out) {
        String why = "root helper ended";
        try (DataInputStream in = new DataInputStream(p.getInputStream())) {
            // skip anything the shell may print before our marker
            int seen = 0;
            while (seen < RootRecorder.MAGIC.length) {
                int b = in.read();
                if (b < 0) throw new EOFException();
                seen = b == RootRecorder.MAGIC[seen] ? seen + 1 : b == RootRecorder.MAGIC[0] ? 1 : 0;
            }
            int rate = in.readInt(), ch = in.readInt();
            if (rate < 8000 || rate > 192000 || ch < 1 || ch > 8) throw new IOException("bad header");
            byte[] raw = new byte[rate / 20 * ch * 2];
            short[] pcm = new short[raw.length / 2];
            while (running) {
                in.readFully(raw);
                ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
                out.pcm(pcm, pcm.length / ch, rate, ch);
            }
        } catch (IOException e) {
            if (e.getMessage() != null) why = e.getMessage();
        }
        if (running) out.ended(why);
    }

    @Override public void stop() {
        running = false;
        Process p = process;
        if (p == null) return;
        try { p.getOutputStream().close(); } catch (IOException ignored) { }
        try { p.getInputStream().close(); } catch (IOException ignored) { }    // the helper exits on a broken pipe
        p.destroy();
    }
}
