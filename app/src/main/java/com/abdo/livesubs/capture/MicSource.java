package com.abdo.livesubs.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;

/**
 * A microphone near the speaker, or a cheap USB sound card fed from the box's AV output. The last
 * resort that works with every channel, whatever the box hides from apps.
 */
public final class MicSource extends RecorderSource {

    private final Context ctx;

    public MicSource(Context c) { ctx = c; }

    @Override public String label() { return "الميكروفون"; }

    @Override public double threshold() { return 0.004; }

    public static boolean available(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) if (isInput(d)) return true;
        return false;
    }

    private static boolean isInput(AudioDeviceInfo d) {
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_LINE_ANALOG:
            case AudioDeviceInfo.TYPE_LINE_DIGITAL:
            case AudioDeviceInfo.TYPE_AUX_LINE:
            case AudioDeviceInfo.TYPE_BUILTIN_MIC:
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                return true;
            default:
                return false;
        }
    }

    @SuppressLint("MissingPermission")
    @Override protected AudioRecord open() {
        // VOICE_RECOGNITION: no noise suppression, which would eat a voice coming from a loudspeaker
        int[] sources = {MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC};
        int[] rates = {48000, 16000, 44100};
        for (int src : sources) {
            for (int rate : rates) {
                int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) continue;
                AudioRecord r;
                try {
                    r = new AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                            Math.max(min * 2, rate * 2 / 5));
                } catch (IllegalArgumentException e) {
                    continue;
                }
                if (r.getState() == AudioRecord.STATE_INITIALIZED) {
                    preferCable(r);
                    return r;
                }
                r.release();
            }
        }
        throw new IllegalStateException("no microphone");
    }

    /** A USB or line input beats a built-in microphone: it is probably wired to the box itself. */
    private void preferCable(AudioRecord r) {
        AudioManager am = ctx.getSystemService(AudioManager.class);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET
                    || t == AudioDeviceInfo.TYPE_LINE_ANALOG || t == AudioDeviceInfo.TYPE_AUX_LINE) {
                r.setPreferredDevice(d);
                return;
            }
        }
    }
}
