package com.jdkshen.aijspro.ui.main;

import androidx.annotation.CallSuper;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import androidx.fragment.app.Fragment;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import android.view.View;

import com.stardust.util.BackPressedHandler;

/**
 * Created by Stardust on 2017/8/22.
 */

public abstract class ViewPagerFragment extends Fragment implements BackPressedHandler {

    protected static final int ROTATION_GONE = -1;

    private final int mFabRotation;
    private final int mFabDescription;
    private FloatingActionButton mFab;
    private boolean mShown;
    private View.OnClickListener mOnFabClickListener = v -> onFabClick((FloatingActionButton) v);

    public ViewPagerFragment(int fabRotation) {
        this(fabRotation, 0);
    }

    protected ViewPagerFragment(int fabRotation, @androidx.annotation.StringRes int description) {
        mFabRotation = fabRotation;
        mFabDescription = description;
    }

    public void setFab(FloatingActionButton fab) {
        mFab = fab;
        if (mShown) {
            updateFab();
        }
    }

    protected abstract void onFabClick(FloatingActionButton fab);

    @CallSuper
    public void onPageShow() {
        mShown = true;
        updateFab();
    }

    private void updateFab() {
        // Visibility may arrive before the host binds its view (for example on restore).
        if (mFab == null) {
            return;
        }
        if (mFabRotation == ROTATION_GONE) {
            if (mFab.getVisibility() == View.VISIBLE) {
                mFab.hide();
            }
            mFab.setOnClickListener(null);
            return;
        }
        mFab.setContentDescription(mFabDescription == 0 ? null : mFab.getResources().getText(mFabDescription));
        mFab.setOnClickListener(mOnFabClickListener);
        if (mFab.getVisibility() != View.VISIBLE) {
            mFab.setRotation(mFabRotation);
            mFab.show();
        } else if (Math.abs(mFab.getRotation() - mFabRotation) > 0.1f) {
            mFab.animate()
                    .rotation(mFabRotation)
                    .setDuration(300)
                    .setInterpolator(new FastOutSlowInInterpolator())
                    .start();
        }
    }


    @CallSuper
    public void onPageHide() {
        mShown = false;
    }

    public boolean isShown() {
        return mShown;
    }
}
