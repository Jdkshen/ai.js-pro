package org.example.aijspro.k40.audiod9a3a974;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.TextView;

/** A short, silent local media session. This APK requests no permissions. */
public final class Pick extends Activity {
    private static final String TAG = "Api98Headset";
    private static final int RATE = 16000, SECONDS = 8;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioTrack track;
    private MediaSession session;
    private TextView status;
    private long started;
    private int received;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(20);
        status.setText("Starting silent audio");
        setContentView(status);
    }

    private void log(String message) {
        Log.d(TAG, "pid=" + Process.myPid() + " run=" + started + " " + message);
    }

    private boolean accept(KeyEvent event, String channel) {
        if (event == null || event.getKeyCode() != KeyEvent.KEYCODE_HEADSETHOOK ||
                session == null || !session.isActive() || track == null ||
                track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) return false;
        int frames = track.getPlaybackHeadPosition();
        if (frames <= 0 || frames >= RATE * SECONDS) return false;
        received++;
        String action = event.getAction() == KeyEvent.ACTION_DOWN ? "DOWN" :
                event.getAction() == KeyEvent.ACTION_UP ? "UP" : "MULTIPLE";
        log("KEY channel=" + channel + " code=" + event.getKeyCode() + " action=" + action +
                " when=" + event.getEventTime() + " down=" + event.getDownTime() +
                " repeat=" + event.getRepeatCount() + " frames=" + frames + " count=" + received);
        status.setText("Headset hook   " + received + "\n" + action);
        return true;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return accept(event,"activity") || super.dispatchKeyEvent(event);
    }

    @Override protected void onResume() {
        super.onResume();
        started = SystemClock.uptimeMillis();
        received = 0;
        AudioManager audio = (AudioManager)getSystemService(AUDIO_SERVICE);
        if (audio == null || audio.getMode() != AudioManager.MODE_NORMAL || audio.isMusicActive()) {
            log("BUSY");
            status.setText("Audio already in use");
            finish();
            return;
        }
        try {
            AudioAttributes attr = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
            AudioFormat format = new AudioFormat.Builder().setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            // Signed 16-bit zeros are digital silence. No audio focus or volume changes.
            short[] silence = new short[RATE * SECONDS];
            track = new AudioTrack.Builder().setAudioAttributes(attr).setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(2 * silence.length).build();
            if (track.write(silence,0,silence.length) != silence.length)
                throw new IllegalStateException("short PCM write");
            session = new MediaSession(this,TAG);
            session.setPlaybackToLocal(attr);
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public boolean onMediaButtonEvent(Intent intent) {
                    return Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction()) &&
                            accept((KeyEvent)intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT),"session");
                }
            },handler);
            session.setActive(true);
            track.play();
            session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING,0,1f).build());
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (track == null) return;
                    int frames = track.getPlaybackHeadPosition();
                    if (frames == 0 && SystemClock.uptimeMillis()-started < 1500) {
                        handler.postDelayed(this,100);
                    } else if (frames > 0 && session.isActive()) {
                        status.setText("Listening for headset hook");
                        log("READY frames=" + frames + " rate=" + RATE + " seconds=" + SECONDS);
                    } else {
                        log("NO_PLAYBACK");
                        stopPlayback();
                        finish();
                    }
                }
            },300);
            handler.postDelayed(new Runnable() {
                @Override public void run() { stopPlayback(); finish(); }
            },SECONDS * 1000L);
        } catch (RuntimeException problem) {
            log("ERROR " + problem);
            stopPlayback();
            finish();
        }
    }

    private void stopPlayback() {
        handler.removeCallbacksAndMessages(null);
        MediaSession oldSession = session;
        AudioTrack oldTrack = track;
        session = null;
        track = null;
        if (oldSession == null && oldTrack == null) return;
        try {
            if (oldSession != null) {
                try { oldSession.setActive(false); }
                finally { oldSession.release(); }
            }
        } finally {
            if (oldTrack != null) {
                try {
                    if (oldTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) oldTrack.stop();
                } finally { oldTrack.release(); }
            }
            log("RELEASED count=" + received);
        }
    }

    @Override protected void onPause() {
        try { stopPlayback(); } finally { super.onPause(); }
    }

    @Override protected void onDestroy() {
        try { stopPlayback(); } finally { super.onDestroy(); }
    }
}
