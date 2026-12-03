package com.stardust.autojs.core.image.capture;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import androidx.annotation.RequiresApi;

import com.stardust.app.OnActivityResultDelegate;

/**
 * Created by Stardust on 2017/5/17.
 */

public interface ScreenCaptureRequester {

    void cancel();

    interface Callback {

        void onRequestResult(int result, Intent data);

    }

    void request();

    void setOnActivityResultCallback(Callback callback);

    abstract class AbstractScreenCaptureRequester implements ScreenCaptureRequester {

        protected Callback mCallback;
        protected Intent mResult;
        private long attempt;
        private boolean completed;

        @Override
        public synchronized void setOnActivityResultCallback(Callback callback) {
            attempt++;
            completed = false;
            mResult = null;
            mCallback = callback;
        }

        public void onResult(int resultCode, Intent data) {
            callbackForRequest().onRequestResult(resultCode, data);
        }

        protected synchronized Callback callbackForRequest() {
            final long expected = attempt;
            return (resultCode, data) -> {
                Callback callback;
                synchronized (AbstractScreenCaptureRequester.this) {
                    if (expected != attempt || completed) return;
                    completed = true;
                    mResult = data;
                    callback = mCallback;
                    mCallback = null;
                }
                if (callback != null) callback.onRequestResult(resultCode, data);
            };
        }

        @Override
        public void cancel() {
            onResult(Activity.RESULT_CANCELED, null);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    class ActivityScreenCaptureRequester extends AbstractScreenCaptureRequester implements ScreenCaptureRequester, OnActivityResultDelegate {

        private static final int REQUEST_CODE_MEDIA_PROJECTION = 17777;
        private OnActivityResultDelegate.Mediator mMediator;
        private Activity mActivity;

        public ActivityScreenCaptureRequester(Mediator mediator, Activity activity) {
            mMediator = mediator;
            mActivity = activity;
            mMediator.addDelegate(REQUEST_CODE_MEDIA_PROJECTION, this);
        }


        @Override
        public void request() {
            MediaProjectionManager manager = (MediaProjectionManager)
                    mActivity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            // Let the user choose one app or the entire display on systems that support it.
            Intent intent = ScreenCaptureIntents.create(manager);
            // The system dialog stays visible until the user confirms or cancels.
            mActivity.startActivityForResult(intent, REQUEST_CODE_MEDIA_PROJECTION);
        }

        @Override
        public void onActivityResult(int requestCode, int resultCode, Intent data) {
            mMediator.removeDelegate(this);
            onResult(resultCode, data);
        }
    }

}
