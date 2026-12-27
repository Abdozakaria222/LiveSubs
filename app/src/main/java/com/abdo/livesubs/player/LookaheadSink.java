package com.abdo.livesubs.player;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Sits in front of an audio track that holds several seconds. The decoder fills the track well before the
 * sound is played, so a copy taken here reaches the recognizer that much ahead of the picture.
 */
@OptIn(markerClass = UnstableApi.class)
public final class LookaheadSink extends ForwardingAudioSink {

    public interface Tap {
        /** @param atMs position of the first frame on the clock that {@link #positionMs()} uses */
        void pcm(short[] data, int frames, int rate, int channels, long atMs);
        void jumped();
    }

    private final Tap tap;
    private int rate, channels, encoding = C.ENCODING_INVALID;
    private boolean handing;                // the current buffer has been copied but is not used up yet
    private volatile long positionUs = CURRENT_POSITION_NOT_SET;

    public LookaheadSink(AudioSink sink, Tap tap) {
        super(sink);
        this.tap = tap;
    }

    /** What is coming out of the television right now, or a very negative number before it starts. */
    public long positionMs() {
        long p = positionUs;
        return p == CURRENT_POSITION_NOT_SET ? Long.MIN_VALUE : p / 1000;
    }

    /** Compressed sound is only passed through when this device cannot decode it at all. */
    private static boolean mustDecode(Format f) {
        if (MimeTypes.AUDIO_RAW.equals(f.sampleMimeType) || f.sampleMimeType == null) return false;
        try {
            return !MediaCodecUtil.getDecoderInfos(f.sampleMimeType, false, false).isEmpty();
        } catch (MediaCodecUtil.DecoderQueryException e) {
            return false;
        }
    }

    @Override public boolean supportsFormat(Format f) { return !mustDecode(f) && super.supportsFormat(f); }

    @Override public int getFormatSupport(Format f) {
        return mustDecode(f) ? SINK_FORMAT_UNSUPPORTED : super.getFormatSupport(f);
    }

    @Override public void configure(Format f, int size, @Nullable int[] outputChannels) throws ConfigurationException {
        boolean raw = MimeTypes.AUDIO_RAW.equals(f.sampleMimeType);
        encoding = raw ? f.pcmEncoding : C.ENCODING_INVALID;
        rate = f.sampleRate;
        channels = f.channelCount;
        super.configure(f, size, outputChannels);
    }

    @Override public boolean handleBuffer(ByteBuffer b, long timeUs, int units)
            throws InitializationException, WriteException {
        if (!handing) {
            copy(b, timeUs);
            handing = true;
        }
        boolean done = super.handleBuffer(b, timeUs, units);
        if (done) handing = false;
        return done;
    }

    private void copy(ByteBuffer b, long timeUs) {
        ByteBuffer d = b.duplicate().order(ByteOrder.nativeOrder());
        short[] pcm;
        if (encoding == C.ENCODING_PCM_16BIT) {
            pcm = new short[d.remaining() / 2];
            d.asShortBuffer().get(pcm);
        } else if (encoding == C.ENCODING_PCM_FLOAT) {
            pcm = new short[d.remaining() / 4];
            for (int i = 0; i < pcm.length; i++) {
                pcm[i] = (short) Math.max(-32768, Math.min(32767, d.getFloat() * 32767));
            }
        } else {
            return;
        }
        if (channels > 0 && pcm.length >= channels) tap.pcm(pcm, pcm.length / channels, rate, channels, timeUs / 1000);
    }

    @Override public long getCurrentPositionUs(boolean ended) {
        long p = super.getCurrentPositionUs(ended);
        positionUs = p;
        return p;
    }

    @Override public void flush() {
        handing = false;
        positionUs = CURRENT_POSITION_NOT_SET;
        tap.jumped();
        super.flush();
    }
}
