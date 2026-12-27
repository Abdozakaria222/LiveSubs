package com.abdo.livesubs.capture;

import android.media.AudioRecord;
import android.os.Process;

/** Reads an {@link AudioRecord} until it is told to stop. */
abstract class RecorderSource implements AudioSource {

    private volatile boolean running;
    private Thread thread;
    private AudioRecord record;

    /** A recorder ready to start; format 16-bit PCM. */
    protected abstract AudioRecord open() throws Exception;

    @Override public final void start(Out out) throws Exception {
        record = open();
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            throw new IllegalStateException("AudioRecord did not open");
        }
        record.startRecording();
        if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            record.release();
            throw new IllegalStateException("recording was refused");
        }
        running = true;
        final AudioRecord r = record;
        thread = new Thread(() -> loop(r, out), "capture");
        thread.start();
    }

    private void loop(AudioRecord r, Out out) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        int rate = r.getSampleRate(), ch = r.getChannelCount();
        short[] buf = new short[rate / 20 * ch];                 // 50 ms
        String why = null;
        while (running) {
            int n = r.read(buf, 0, buf.length);
            if (n > 0) out.pcm(buf, n / ch, rate, ch);
            else if (n < 0) { why = "read " + n; break; }
        }
        try { r.stop(); } catch (IllegalStateException ignored) { }
        r.release();
        if (running) out.ended(why);
    }

    @Override public void stop() {
        running = false;
        Thread t = thread;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(600); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
}
