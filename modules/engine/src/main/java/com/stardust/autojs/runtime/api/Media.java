package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.MediaScannerConnection;
import android.net.Uri;

import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.pio.UncheckedIOException;
import com.stardust.util.MimeTypes;

import java.io.IOException;

/**
 * Created by Stardust on 2018/2/12.
 */

public class Media implements MediaScannerConnection.MediaScannerConnectionClient {

    private final Context mContext;
    private MediaPlayerWrapper mMediaPlayer;
    private ScriptRuntime mRuntime;
    private AudioManager mAudioManager;

    public Media(Context context, ScriptRuntime runtime) {
        mContext = context.getApplicationContext();
        mRuntime = runtime;
    }

    private AudioManager audioManager() {
        if (mAudioManager == null) {
            Context context = mRuntime.uiHandler.getContext();
            mAudioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        }
        return mAudioManager;
    }

    public int getVolume() {
        return audioManager().getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    public int getMaxVolume() {
        return audioManager().getStreamMaxVolume(AudioManager.STREAM_MUSIC);
    }

    public int setVolume(int volume) {
        AudioManager audio = audioManager();
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int target = Math.max(0, Math.min(volume, max));
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    public void scanFile(String path) {
        String mimeType = MimeTypes.fromFileOr(path, null);
        // Connect on demand. A script may scan again after recycle().
        MediaScannerConnection.scanFile(mContext, new String[]{mRuntime.files.path(path)},
                new String[]{mimeType}, this);
    }

    @Override
    public void onMediaScannerConnected() {

    }

    public void playMusic(String path, float volume) {
        playMusic(path, volume, false);
    }

    public void playMusic(String path) {
        playMusic(path, 1.0f);
    }

    public synchronized void playMusic(String path, float volume, boolean looping) {
        path = mRuntime.files.path(path);
        if (mMediaPlayer == null) {
            mMediaPlayer = new MediaPlayerWrapper();
        }
        mMediaPlayer.stopAndReset();
        try {
            mMediaPlayer.setDataSource(path);
            mMediaPlayer.setVolume(volume, volume);
            mMediaPlayer.setLooping(looping);
            mMediaPlayer.prepare();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        mMediaPlayer.start();
    }

    public synchronized void musicSeekTo(int m) {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.seekTo(m);
    }

    public synchronized boolean isMusicPlaying() {
        return mMediaPlayer != null && mMediaPlayer.isPlaying();
    }

    public synchronized void pauseMusic() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.pause();
    }

    public synchronized void resumeMusic() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.start();
    }

    public synchronized int getMusicDuration() {
        if (mMediaPlayer == null) {
            return 0;
        }
        return mMediaPlayer.getDuration();
    }

    public synchronized int getMusicCurrentPosition() {
        if (mMediaPlayer == null)
            return -1;
        return mMediaPlayer.getCurrentPosition();
    }

    public synchronized void stopMusic() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.stop();
    }


    @Override
    public void onScanCompleted(String path, Uri uri) {

    }

    public synchronized void recycle() {
        if (mMediaPlayer != null) {
            MediaPlayerWrapper player = mMediaPlayer;
            mMediaPlayer = null;
            player.release();
        }
    }

    private static class MediaPlayerWrapper extends MediaPlayer {

        static final int STATE_NOT_INITIALIZED = 0;
        static final int STATE_PREPARING = 1;
        static final int STATE_PREPARED = 2;
        static final int STATE_START = 3;
        static final int STATE_PAUSED = 4;
        static final int STATE_STOPPED = 5;
        static final int STATE_RELEASED = 6;

        private int mState = STATE_NOT_INITIALIZED;

        public int getState() {
            return mState;
        }

        @Override
        public void prepare() throws IOException, IllegalStateException {
            mState = STATE_PREPARING;
            super.prepare();
            mState = STATE_PREPARED;
        }

        @Override
        public void prepareAsync() throws IllegalStateException {
            throw new UnsupportedOperationException();
        }

        @Override
        public void start() throws IllegalStateException {
            super.start();
            mState = STATE_START;
        }

        @Override
        public void stop() throws IllegalStateException {
            super.stop();
            mState = STATE_STOPPED;
        }

        @Override
        public void pause() throws IllegalStateException {
            super.pause();
            mState = STATE_PAUSED;
        }

        @Override
        public void release() {
            super.release();
            mState = STATE_RELEASED;
        }

        @Override
        public void reset() {
            super.reset();
            mState = STATE_NOT_INITIALIZED;
        }

        public void stopAndReset() {
            try {
                if (mState == STATE_START || mState == STATE_PAUSED) {
                    stop();
                }
                if (mState != STATE_NOT_INITIALIZED) {
                    reset();
                }
            } catch (IllegalStateException ignored) {

            }
        }
    }
}
