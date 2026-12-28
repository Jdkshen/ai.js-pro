package org.example.aijspro.k40.p1394654e;

import android.app.Activity;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.Button;

/** No permissions. Test one full-screen control and log only non-text fixture input. */
public final class Pick extends Activity {
    private static final String TAG = "Api99Pick";
    private int taps;
    private Button target;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        target = new Button(this);
        target.setText("API 99 · Ready");
        target.setTextSize(24);
        target.setBackgroundColor(Color.rgb(227,234,255));
        target.setTextColor(Color.rgb(38,48,86));
        target.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                target.setText("API 99 · "+ ++taps);
                Log.i(TAG, "tap " + taps);
            }
        });
        setContentView(target);
    }
    @Override public boolean onTrackballEvent(MotionEvent e) {
        Log.i(TAG, "roll " + e.getX() + " " + e.getY());
        return true;
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int k = event.getKeyCode();
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_CAMERA ||
                k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) {
            Log.i(TAG, "key " + k + " " + event.getAction());
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}
