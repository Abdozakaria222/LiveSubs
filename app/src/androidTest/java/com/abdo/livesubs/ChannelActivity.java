package com.abdo.livesubs;

import android.app.Activity;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;

/** Plays a test clip from this APK's assets, like any other television app would. "--es clip name.mp4" picks another. */
public final class ChannelActivity extends Activity implements SurfaceHolder.Callback {

    private MediaPlayer player;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        SurfaceView v = new SurfaceView(this);
        v.getHolder().addCallback(this);
        setContentView(v);
    }

    @Override public void surfaceCreated(SurfaceHolder h) {
        String clip = getIntent().getStringExtra("clip");
        try (AssetFileDescriptor f = getAssets().openFd(clip == null ? "clip.mp4" : clip)) {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            player.setDataSource(f);
            player.setDisplay(h);
            player.prepare();
            player.start();
            Log.i("LiveSubs", "CHANNEL started");
        } catch (Exception e) {
            Log.e("LiveSubs", "CHANNEL failed", e);
        }
    }

    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        if (player != null) { player.release(); player = null; }
    }
}
