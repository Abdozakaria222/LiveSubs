package com.abdo.livesubs.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.os.Build;
import android.os.Looper;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Runs as root in a process of its own ({@code app_process}), records and writes raw samples to standard
 * output. Mode "mix" asks the audio policy for a copy of everything that is playing while it keeps coming
 * out of the television; a number opens that audio source directly. The policy calls are the same hidden
 * framework methods that scrcpy uses for its audio forwarding.
 */
@SuppressLint({"PrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "MissingPermission"})
public final class RootRecorder {

    static final byte[] MAGIC = {'L', 'S', 'P', 'C', 'M', '1'};

    private RootRecorder() { }

    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            Context ctx = systemContext();
            AudioRecord r = args.length > 0 && args[0].equals("mix") ? openAnyMix(ctx) : openSource(ctx, Integer.parseInt(args[0]));
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("not recording");
            pump(r);
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.err.println("recorder: " + c);
            System.exit(1);
        }
        System.exit(0);
    }

    private static void pump(AudioRecord r) throws Exception {
        int rate = r.getSampleRate(), ch = r.getChannelCount();
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 16384));
        out.write(MAGIC);
        out.writeInt(rate);
        out.writeInt(ch);
        short[] pcm = new short[rate / 50 * ch];
        byte[] raw = new byte[pcm.length * 2];
        while (true) {
            int n = r.read(pcm, 0, pcm.length);
            if (n < 0) throw new IllegalStateException("read " + n);
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, 0, n);
            out.write(raw, 0, n * 2);           // throws when the app has gone away
            out.flush();
        }
    }

    private static Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        return (Context) at.getMethod("getSystemContext").invoke(thread);
    }

    private static AudioFormat format(int rate, int mask) {
        return new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(mask).build();
    }

    private static AudioRecord openSource(Context ctx, int source) {
        int[][] tries = {{48000, AudioFormat.CHANNEL_IN_STEREO}, {44100, AudioFormat.CHANNEL_IN_STEREO},
                {48000, AudioFormat.CHANNEL_IN_MONO}, {16000, AudioFormat.CHANNEL_IN_MONO}};
        RuntimeException last = null;
        for (int[] t : tries) {
            try {
                AudioRecord.Builder b = new AudioRecord.Builder()
                        .setAudioFormat(format(t[0], t[1])).setBufferSizeInBytes(t[0] * 4 / 5);
                // setAudioSource() refuses the system-only sources, the hidden attribute does not
                AudioAttributes.Builder a = new AudioAttributes.Builder();
                AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class).invoke(a, source);
                Method set = AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class);
                set.invoke(b, a.build());
                if (Build.VERSION.SDK_INT >= 31) b.setContext(ctx);
                AudioRecord r = b.build();
                if (r.getState() == AudioRecord.STATE_INITIALIZED) return r;
                r.release();
            } catch (ReflectiveOperationException e) {
                last = new RuntimeException(e);
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw last != null ? last : new IllegalStateException("source " + source + " unavailable");
    }

    /**
     * Privileged capture also includes apps that were built for old Android versions or forbid recording, but the
     * system only allows it in telephone quality: one channel, 16 kHz. That is exactly what the recognizer needs.
     */
    private static AudioRecord openAnyMix(Context ctx) throws Exception {
        try {
            return openMix(ctx, true, format(16000, AudioFormat.CHANNEL_OUT_MONO));
        } catch (Exception e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            System.err.println("recorder: privileged mix: " + c);
            return openMix(ctx, false, format(48000, AudioFormat.CHANNEL_OUT_STEREO));
        }
    }

    /** AudioPolicy with one mix: match all media, copy it to us and still play it on the device. */
    private static AudioRecord openMix(Context ctx, boolean privileged, AudioFormat format) throws Exception {
        String p = "android.media.audiopolicy.";
        Class<?> ruleC = Class.forName(p + "AudioMixingRule"), ruleB = Class.forName(p + "AudioMixingRule$Builder");
        Class<?> mixC = Class.forName(p + "AudioMix"), mixB = Class.forName(p + "AudioMix$Builder");
        Class<?> polC = Class.forName(p + "AudioPolicy"), polB = Class.forName(p + "AudioPolicy$Builder");

        Object rule = ruleB.getConstructor().newInstance();
        int matchUsage = ruleC.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null);
        if (Build.VERSION.SDK_INT >= 31) {
            ruleB.getMethod("setTargetMixRole", int.class).invoke(rule, ruleC.getField("MIX_ROLE_PLAYERS").getInt(null));
        }
        for (int usage : new int[]{AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_UNKNOWN, AudioAttributes.USAGE_GAME}) {
            Object attr = new AudioAttributes.Builder().setUsage(usage).build();
            if (Build.VERSION.SDK_INT >= 31) {
                ruleB.getMethod("addMixRule", int.class, Object.class).invoke(rule, matchUsage, attr);
            } else {
                ruleB.getMethod("addRule", AudioAttributes.class, int.class).invoke(rule, attr, matchUsage);
            }
        }
        try {
            if (privileged) ruleB.getMethod("allowPrivilegedPlaybackCapture", boolean.class).invoke(rule, true);
        } catch (NoSuchMethodException ignored) { }
        Object mixingRule = ruleB.getMethod("build").invoke(rule);

        Object mb = mixB.getConstructor(ruleC).newInstance(mixingRule);
        mixB.getMethod("setFormat", AudioFormat.class).invoke(mb, format);
        mixB.getMethod("setRouteFlags", int.class).invoke(mb, mixC.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null));
        Object mix = mixB.getMethod("build").invoke(mb);

        Object pb = polB.getConstructor(Context.class).newInstance(ctx);
        polB.getMethod("addMix", mixC).invoke(pb, mix);
        Object policy = polB.getMethod("build").invoke(pb);

        Method reg = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", polC);
        reg.setAccessible(true);
        int res = (int) reg.invoke(null, policy);
        if (res != 0) throw new IllegalStateException("registerAudioPolicy " + res);
        AudioRecord r = (AudioRecord) polC.getMethod("createAudioRecordSink", mixC).invoke(policy, mix);
        if (r == null || r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("no mix record");
        return r;
    }
}
