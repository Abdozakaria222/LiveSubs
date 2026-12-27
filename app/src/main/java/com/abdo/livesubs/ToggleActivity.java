package com.abdo.livesubs;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** Second icon in the launcher: one press turns the subtitles on or off. */
public final class ToggleActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (CaptionService.mode != CaptionService.OFF) {
            CaptionService.stop(this);
            Toast.makeText(this, "أُوقفت الترجمة", Toast.LENGTH_SHORT).show();
        } else {
            startActivity(new Intent(this, MainActivity.class).putExtra(MainActivity.START_NOW, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        }
        finish();
    }
}
