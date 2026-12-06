package com.stardust.autojs.core.ui.attribute;

import android.os.Build;
import android.view.View;
import android.widget.ProgressBar;

import com.stardust.autojs.core.ui.inflater.ResourceParser;

/** Shared range attributes for ProgressBar and subclasses such as SeekBar. */
public class ProgressBarAttributes extends ViewAttributes {

    private Range pendingRange;

    public ProgressBarAttributes(ResourceParser resourceParser, View view) {
        super(resourceParser, view);
    }

    @Override
    public ProgressBar getView() {
        return (ProgressBar) super.getView();
    }

    @Override
    protected void onRegisterAttrs() {
        super.onRegisterAttrs();
        registerAttr("min", () -> Integer.toString(getMinimum()), this::setMinimum);
        registerAttr("max", () -> Integer.toString(getView().getMax()), this::setMaximum);
        registerAttr("progress", () -> Integer.toString(getView().getProgress()), this::setProgress);
        registerAttr("secondaryProgress", () -> Integer.toString(getView().getSecondaryProgress()),
                this::setSecondaryProgress);
    }

    /** Collect resolved XML values before setting the framework range and progress. */
    public void applyLayoutAttributes(Runnable applyAttributes) {
        if (pendingRange != null) {
            applyAttributes.run();
            return;
        }
        Range range = new Range();
        pendingRange = range;
        try {
            applyAttributes.run();
        } finally {
            pendingRange = null;
        }
        applyRange(range);
    }

    private void applyRange(Range range) {
        ProgressBar view = getView();
        Integer minimum = range.minimum;
        Integer maximum = range.maximum;
        if (minimum != null && maximum != null) {
            maximum = Math.max(minimum, maximum);
            if (maximum < getMinimum()) {
                // Lower the current minimum first so Android accepts the new maximum.
                applyMinimum(minimum);
                minimum = null;
            }
        }
        if (maximum != null) view.setMax(maximum);
        if (minimum != null) applyMinimum(minimum);
        if (range.progress != null) view.setProgress(range.progress);
        if (range.secondaryProgress != null) view.setSecondaryProgress(range.secondaryProgress);
    }

    private int getMinimum() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? getView().getMin() : 0;
    }

    private void setMinimum(String value) {
        int minimum = Integer.parseInt(value.trim());
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && minimum != 0) {
            throw new IllegalArgumentException("非零 min 需要 Android 8.0（API 26）或更新版本");
        }
        if (pendingRange == null) applyMinimum(minimum);
        else pendingRange.minimum = minimum;
    }

    private void applyMinimum(int minimum) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getView().setMin(minimum);
    }

    private void setMaximum(String value) {
        int maximum = Integer.parseInt(value.trim());
        if (pendingRange == null) getView().setMax(maximum);
        else pendingRange.maximum = maximum;
    }

    private void setProgress(String value) {
        int progress = Integer.parseInt(value.trim());
        if (pendingRange == null) getView().setProgress(progress);
        else pendingRange.progress = progress;
    }

    private void setSecondaryProgress(String value) {
        int secondaryProgress = Integer.parseInt(value.trim());
        if (pendingRange == null) getView().setSecondaryProgress(secondaryProgress);
        else pendingRange.secondaryProgress = secondaryProgress;
    }

    private static final class Range {
        Integer minimum;
        Integer maximum;
        Integer progress;
        Integer secondaryProgress;
    }
}
