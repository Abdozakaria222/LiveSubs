package com.abdo.livesubs;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import com.abdo.livesubs.core.CueTrack;
import com.abdo.livesubs.core.SentenceTracker;
import com.abdo.livesubs.engine.LiveEngine;
import com.abdo.livesubs.player.LookaheadSink;
import com.abdo.livesubs.ui.Kit;
import com.abdo.livesubs.ui.SubtitleView;

/**
 * Plays a stream a few seconds behind the broadcast. The recognizer hears it first, so every subtitle is
 * ready in time and appears exactly with the voice, as if the channel had been subtitled by hand.
 */
@OptIn(markerClass = UnstableApi.class)
public final class PlayerActivity extends Activity implements Player.Listener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private FrameLayout page;
    private SurfaceView surface;
    private SubtitleView captions;
    private TextView note;
    private ExoPlayer player;
    private LiveEngine engine;
    private CueTrack cues;
    private LookaheadSink sink;
    private Uri uri;
    private boolean asHls, visible;
    private int retries, late;
    private String status = "";
    public static volatile String debug = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        page = new FrameLayout(this);
        page.setBackgroundColor(0xFF000000);
        surface = new SurfaceView(this);
        page.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        captions = new SubtitleView(this, prefs);
        page.addView(captions, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        note = Kit.text(this, "", 16, Kit.TEXT, true);
        note.setBackgroundColor(0xB0101828);
        int p = Kit.dp(this, 10);
        note.setPadding(p * 2, p, p * 2, p);
        note.setVisibility(View.GONE);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        page.addView(note, np);
        setContentView(page);
        page.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
        page.addOnLayoutChangeListener((v, l, t, r, bo, ol, ot, or, ob) -> {
            FrameLayout.LayoutParams c = (FrameLayout.LayoutParams) captions.getLayoutParams();
            int m = (bo - t) * prefs.margin() / 100;
            if (c.bottomMargin != m) { c.bottomMargin = m; v.post(() -> captions.setLayoutParams(c)); }
        });
        uri = getIntent().getData();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        close();
        uri = i.getData();
        asHls = false;
        retries = 0;
        open();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (CaptionService.mode == CaptionService.LIVE) CaptionService.stop(this);      // one translator is enough
        open();
    }

    @Override protected void onStop() {
        visible = false;
        close();
        super.onStop();
    }

    private void open() {
        if (uri == null || player != null || !visible) return;
        int delay = prefs.delay() * 1000;
        float dpWide = getResources().getConfiguration().screenWidthDp;
        cues = new CueTrack(Prefs.lineChars(prefs.font(), dpWide));
        engine = new LiveEngine(this, prefs, false, new LiveEngine.Output() {
            @Override public void partial(long id, String ar) { }
            @Override public void done(SentenceTracker.Piece p, String source, String ar) {
                cues.add(p.startMs, p.endMs, ar);
                long left = sink == null ? 0 : p.startMs - sink.positionMs();
                debug = "ready " + left + " ms before it is needed";
                late = left < 0 ? late + 1 : 0;
                if (late == 4 && engine != null) engine.tooSlow();
                Journal.add("player: " + debug);
            }
            @Override public void status(String t, int ms) { main.post(() -> say(t, ms)); }
        });
        CaptionService.engine = engine;
        final LiveEngine e = engine;
        final CueTrack track = cues;

        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected AudioSink buildAudioSink(Context c, boolean floats, boolean params) {
                AudioSink big = new DefaultAudioSink.Builder(c)
                        .setEnableFloatOutput(false)
                        .setAudioTrackBufferSizeProvider(new DefaultAudioTrackBufferSizeProvider.Builder()
                                .setMinPcmBufferDurationUs(delay * 1000)
                                .setMaxPcmBufferDurationUs(delay * 1000)
                                .build())
                        .build();
                sink = new LookaheadSink(big, delay - 700, e::caughtUp, new LookaheadSink.Tap() {
                    @Override public void pcm(short[] d, int frames, int rate, int ch, long at) { e.feed(d, frames, rate, ch, at); }
                    @Override public void jumped() { e.flush(); track.clear(); }
                });
                return sink;
            }
        };
        renderers.setEnableDecoderFallback(true);       // when the box's own decoder refuses a channel
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15000).setReadTimeoutMs(20000);
        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
                .setLoadControl(new DefaultLoadControl.Builder()
                        // a live channel arrives no faster than it is played: whatever is not collected
                        // before the start can never be caught up with later
                        .setBufferDurationsMs(delay + 12_000, delay + 45_000, delay + 500, delay + 500)
                        .setPrioritizeTimeOverSizeThresholds(true)
                        .build())
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .build();
        player.addListener(this);
        player.setVideoSurfaceView(surface);
        MediaItem.Builder item = new MediaItem.Builder().setUri(uri);
        if (asHls) item.setMimeType(MimeTypes.APPLICATION_M3U8);
        item.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(delay + 9000L).build());
        player.setMediaItem(item.build());
        player.setPlayWhenReady(true);
        player.prepare();
        say("تجهيز البث والترجمة…", 0);
        main.post(tick);
    }

    private void close() {
        main.removeCallbacksAndMessages(null);
        ExoPlayer old = player;
        player = null;
        if (old != null) {
            old.removeListener(this);       // on a slow box the farewell itself can be reported as an error
            old.release();
        }
        if (engine != null) { engine.close(); engine = null; CaptionService.engine = null; }
        captions.show(java.util.Collections.emptyList());
    }

    /** Follows the sound that is really being played, frame by frame. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (sink != null && cues != null) {
                long pos = sink.positionMs();
                if (pos != Long.MIN_VALUE) {
                    if (engine != null && !sink.holding()) engine.playingAt(pos);
                    captions.show(cues.at(pos));
                    if (status.startsWith("تجهيز البث") && !sink.holding()) say("", 0);
                }
            }
            main.postDelayed(this, 33);
        }
    };

    private final Runnable hide = () -> note.setVisibility(View.GONE);

    private void say(String t, int ms) {
        status = t;
        main.removeCallbacks(hide);
        note.setText(t);
        // in the middle while there is nothing to see yet, in the corner while the film is running
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) note.getLayoutParams();
        boolean running = sink != null && !sink.holding();
        p.gravity = running ? Gravity.TOP | Gravity.RIGHT : Gravity.CENTER;
        int m = running ? Kit.dp(this, 24) : 0;
        p.setMargins(m, m, m, m);
        note.setLayoutParams(p);
        note.setVisibility(t.isEmpty() ? View.GONE : View.VISIBLE);
        if (ms > 0) main.postDelayed(hide, ms);
    }

    // ------------------------------------------------------------------ player events

    @Override public void onVideoSizeChanged(VideoSize s) {
        if (s.width == 0 || s.height == 0 || page.getWidth() == 0) return;
        float ratio = s.width * s.pixelWidthHeightRatio / s.height;
        int w = page.getWidth(), h = page.getHeight();
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (w / ratio <= h) { p.width = w; p.height = Math.round(w / ratio); }
        else { p.height = h; p.width = Math.round(h * ratio); }
        surface.setLayoutParams(p);
    }

    @Override public void onPlaybackStateChanged(int state) {
        if (state == Player.STATE_READY) retries = 0;
        else if (state == Player.STATE_ENDED) say("انتهى التشغيل", 0);
    }

    @Override public void onPlayerError(PlaybackException x) {
        Journal.add("player error " + x.getErrorCodeName(), x);
        if (!asHls && x.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            asHls = true;                               // an HLS stream without the usual ending
        } else if (++retries > 5) {
            say("تعذّر تشغيل هذا الرابط", 0);
            return;
        }
        close();
        say("انقطع البث، أعيد الاتصال…", 0);
        main.postDelayed(this::open, asHls && retries == 0 ? 50 : 1500);
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (player != null) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    boolean on = !player.getPlayWhenReady();
                    player.setPlayWhenReady(on);
                    say(on ? "" : "إيقاف مؤقت", 0);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    return seek(10_000);
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    return seek(-10_000);
                default:
                    break;
            }
        }
        return super.onKeyDown(code, e);
    }

    private boolean seek(long by) {
        if (!player.isCurrentMediaItemSeekable() || player.isCurrentMediaItemLive()) return false;
        player.seekTo(Math.max(0, player.getCurrentPosition() + by));
        long s = Math.max(0, player.getCurrentPosition()) / 1000;
        say(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60), 1200);
        return true;
    }
}
