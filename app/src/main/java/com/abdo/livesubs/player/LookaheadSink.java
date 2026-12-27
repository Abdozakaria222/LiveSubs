package com.abdo.livesubs.player;

import android.os.SystemClock;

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
import java.util.function.BooleanSupplier;

/**
 * Sits in front of an audio track that holds several seconds. The decoder fills the track well before the
 * sound is played, so a copy taken here reaches the recognizer that much ahead of the picture. The sound,
 * and with it the picture, only starts once the track is full and the recognizer has understood its content.
 */
@OptIn(markerClass = UnstableApi.class)
public final class LookaheadSink extends ForwardingAudioSink {

    public interface Tap {
        /** @param atMs position of the first frame on the clock that {@link #positionMs()} uses */
        void pcm(short[] data, int frames, int rate, int channels, long atMs);
        void jumped();
    }

    private static final long PATIENCE_MS = 45_000;         // a player that never starts helps nobody

    private final Tap tap;
    private final long headStartUs;
    private final BooleanSupplier understood;
    private boolean wanted;                 // asked to play
    private volatile boolean going;         // really playing
    private boolean full, ended;            // the track takes no more; there is no more
    private long fedUntilUs = CURRENT_POSITION_NOT_SET;
    private long waitingSince;
    private int rate, channels, encoding = C.ENCODING_INVALID;
    private boolean handing;                // the current buffer has been copied but is not used up yet
    private volatile long positionUs = CURRENT_POSITION_NOT_SET;
    private long firstUs;

    /**
     * @param headStartMs how much sound should be waiting before it starts
     * @param understood  whether the recognizer has worked through everything it was given
     */
    public LookaheadSink(AudioSink sink, int headStartMs, BooleanSupplier understood, Tap tap) {
        super(sink);
        this.headStartUs = headStartMs * 1000L;
        this.understood = understood;
        this.tap = tap;
    }

    // all of these run on the player's own thread

    @Override public void play() {
        wanted = true;
        waitingSince = SystemClock.elapsedRealtime();
        goWhenReady();
    }

    @Override public void pause() {
        wanted = going = false;
        super.pause();
    }

    private void goWhenReady() {
        if (!wanted || going) return;
        long from = positionUs == CURRENT_POSITION_NOT_SET ? firstUs : positionUs;
        boolean enough = full || ended
                || fedUntilUs != CURRENT_POSITION_NOT_SET && fedUntilUs - from >= headStartUs;
        if (enough && understood.getAsBoolean() || SystemClock.elapsedRealtime() - waitingSince > PATIENCE_MS) {
            going = true;
            super.play();
        }
    }

    /** True while the picture is being held. */
    public boolean holding() { return !going; }

    @Override public void playToEndOfStream() throws WriteException {
        ended = true;
        super.playToEndOfStream();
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
        full = !done;
        goWhenReady();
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
        if (channels <= 0 || rate <= 0 || pcm.length < channels) return;
        int frames = pcm.length / channels;
        if (fedUntilUs == CURRENT_POSITION_NOT_SET) firstUs = timeUs;
        fedUntilUs = timeUs + frames * 1_000_000L / rate;
        tap.pcm(pcm, frames, rate, channels, timeUs / 1000);
    }

    @Override public long getCurrentPositionUs(boolean ended) {
        long p = super.getCurrentPositionUs(ended);
        positionUs = p;
        goWhenReady();
        return p;
    }

    @Override public void flush() {
        handing = full = ended = false;
        positionUs = fedUntilUs = CURRENT_POSITION_NOT_SET;
        if (going) {                        // after a jump the head start has to be won again
            going = false;
            super.pause();
        }
        waitingSince = SystemClock.elapsedRealtime();
        tap.jumped();
        super.flush();
    }
}
