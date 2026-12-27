package com.abdo.livesubs.capture;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;

/** Android 10 and later: a clean digital copy of what other apps are playing. */
@TargetApi(29)
final class ProjectionSource extends RecorderSource {

    private final MediaProjection projection;

    ProjectionSource(MediaProjection p) { projection = p; }

    @Override public String label() { return "صوت الجهاز المباشر"; }

    @Override public double threshold() { return 0.0012; }

    @SuppressLint("MissingPermission")      // checked before the service starts
    @Override protected AudioRecord open() {
        AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build();
        RuntimeException first = null;
        // 48 kHz stereo is what nearly every box mixes at; the others are for the odd ones
        int[][] tries = {{48000, AudioFormat.CHANNEL_IN_STEREO}, {44100, AudioFormat.CHANNEL_IN_STEREO},
                {16000, AudioFormat.CHANNEL_IN_MONO}};
        for (int[] t : tries) {
            try {
                AudioRecord r = new AudioRecord.Builder()
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(t[0])
                                .setChannelMask(t[1])
                                .build())
                        .setBufferSizeInBytes(t[0] * 4 / 5)
                        .setAudioPlaybackCaptureConfig(cfg)
                        .build();
                if (r.getState() == AudioRecord.STATE_INITIALIZED) return r;
                r.release();
            } catch (RuntimeException e) {
                if (first == null) first = e;
            }
        }
        throw first != null ? first : new IllegalStateException("playback capture unavailable");
    }
}
