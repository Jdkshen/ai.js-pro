package com.stardust.util;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Point;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;

import static java.lang.System.out;

/**
 * Created by Stardust on 2017/4/26.
 */

public class ScreenMetrics {

    private static int deviceScreenHeight;
    private static int deviceScreenWidth;
    private static boolean initialized = false;
    private static int deviceScreenDensity;
    private static Display display;

    public static void initIfNeeded(Activity activity) {
        if (initialized)
            return;
        DisplayMetrics metrics = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        deviceScreenHeight = metrics.heightPixels;
        deviceScreenWidth = metrics.widthPixels;
        deviceScreenDensity = metrics.densityDpi;
        display = activity.getWindowManager().getDefaultDisplay();
        initialized = true;
    }

    public static int getDeviceScreenHeight() {
        return deviceScreenHeight;
    }

    public static int getDeviceScreenWidth() {
        return deviceScreenWidth;
    }

    public static int getDeviceScreenDensity() {
        return deviceScreenDensity;
    }

    public static int getOrientationAwareScreenWidth(int orientation) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            return getDeviceScreenHeight();
        } else {
            return getDeviceScreenWidth();
        }
    }

    public static int getOrientationAwareScreenHeight(int orientation) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            return getDeviceScreenWidth();
        } else {
            return getDeviceScreenHeight();
        }
    }

    public static int scaleX(int x, int width) {
        if (width == 0 || !initialized)
            return x;
        return x * deviceScreenWidth / width;
    }

    public static int scaleY(int y, int height) {
        if (height == 0 || !initialized)
            return y;
        return y * deviceScreenHeight / height;
    }

    public static int rescaleX(int x, int width) {
        if (width == 0 || !initialized)
            return x;
        return x * width / deviceScreenWidth;
    }

    public static int rescaleY(int y, int height) {
        if (height == 0 || !initialized)
            return y;
        return y * height / deviceScreenHeight;
    }


    // A script may be bound to a secondary display. Never change process-wide metrics.
    private int mTargetWidth;
    private int mTargetHeight;

    public void setTargetSize(int width, int height) {
        mTargetWidth = width;
        mTargetHeight = height;
    }

    private int mDesignWidth;
    private int mDesignHeight;

    public ScreenMetrics(int designWidth, int designHeight) {
        mDesignWidth = designWidth;
        mDesignHeight = designHeight;
    }

    public ScreenMetrics() {
    }

    public void setDesignWidth(int designWidth) {
        mDesignWidth = designWidth;
    }

    public void setDesignHeight(int designHeight) {
        mDesignHeight = designHeight;
    }

    public int scaleX(int x) {
        if (mTargetWidth > 0) return mDesignWidth <= 0 ? x : (int) ((long) x * mTargetWidth / mDesignWidth);
        return scaleX(x, mDesignWidth);
    }

    public int scaleY(int y) {
        if (mTargetHeight > 0) return mDesignHeight <= 0 ? y : (int) ((long) y * mTargetHeight / mDesignHeight);
        return scaleY(y, mDesignHeight);
    }


    public void setScreenMetrics(int width, int height) {
        mDesignWidth = width;
        mDesignHeight = height;
    }

    public int rescaleX(int x) {
        if (mTargetWidth > 0) return mDesignWidth <= 0 ? x : (int) ((long) x * mDesignWidth / mTargetWidth);
        return rescaleX(x, mDesignWidth);
    }


    public int rescaleY(int y) {
        if (mTargetHeight > 0) return mDesignHeight <= 0 ? y : (int) ((long) y * mDesignHeight / mTargetHeight);
        return rescaleY(y, mDesignHeight);
    }
}
