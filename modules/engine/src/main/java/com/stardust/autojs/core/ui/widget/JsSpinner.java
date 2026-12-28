package com.stardust.autojs.core.ui.widget;

import android.content.Context;
import android.content.res.Resources;
import android.content.res.TypedArray;
import com.stardust.autojs.execution.HostedSpinnerDialog;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;

public class JsSpinner extends androidx.appcompat.widget.AppCompatSpinner {

    private float mTextSize = -1;
    private int mTextStyle = -1;
    private int mTextColor = 0;

    private float mEntryTextSize = -1;
    private int mEntryTextStyle = -1;
    private int mEntryTextColor = 0;

    private final boolean dialogMode;

    public JsSpinner(Context context) {
        this(context, (AttributeSet) null);
    }

    public JsSpinner(Context context, int mode) {
        this(context, null, androidx.appcompat.R.attr.spinnerStyle, mode);
    }

    public JsSpinner(Context context, AttributeSet attrs) {
        this(context, attrs, androidx.appcompat.R.attr.spinnerStyle);
    }

    public JsSpinner(Context context, AttributeSet attrs, int defStyleAttr) {
        this(context, attrs, defStyleAttr, -1);
    }

    public JsSpinner(Context context, AttributeSet attrs, int defStyleAttr, int mode) {
        this(context, attrs, defStyleAttr, mode, null);
    }

    public JsSpinner(Context context, AttributeSet attrs, int defStyleAttr, int mode, Resources.Theme popupTheme) {
        super(context, attrs, defStyleAttr, mode, popupTheme);
        if (mode == -1) {
            TypedArray a = context.obtainStyledAttributes(attrs,
                    new int[] {android.R.attr.spinnerMode}, defStyleAttr, 0);
            try { mode = a.getInt(0, -1); } finally { a.recycle(); }
        }
        dialogMode = mode == android.widget.Spinner.MODE_DIALOG;
    }

    public boolean usesDialogMode() { return dialogMode; }

    @Override public boolean performClick() {
        Boolean handled = HostedSpinnerDialog.performClick(this);
        return handled != null ? handled : super.performClick();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // AppCompat's forwarding listener can open an independent PopupWindow
        // on a drag outside the spinner, without ever calling performClick().
        // Cancel just that gesture. Normal click, long press and parent scroll
        // handling still belong to the original widget and script listeners.
        if (!dialogMode && event.getActionMasked() == MotionEvent.ACTION_MOVE
                && (event.getPointerCount() > 1 || event.getX() < 0 || event.getX() >= getWidth()
                || event.getY() < 0 || event.getY() >= getHeight())
                && HostedSpinnerDialog.hasHost(this)) {
            MotionEvent cancel = MotionEvent.obtain(event);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.onTouchEvent(cancel);
            } finally {
                cancel.recycle();
            }
            return true;
        }
        return super.onTouchEvent(event);
    }


    public float getTextSize() {
        return mTextSize;
    }

    public float getEntryTextSize() {
        return mEntryTextSize;
    }

    public void setEntryTextSize(float entryTextSize) {
        mEntryTextSize = entryTextSize;
    }

    public int getEntryTextStyle() {
        return mEntryTextStyle;
    }

    public void setEntryTextStyle(int entryTextStyle) {
        mEntryTextStyle = entryTextStyle;
    }

    public int getEntryTextColor() {
        return mEntryTextColor;
    }

    public void setEntryTextColor(int entryTextColor) {
        mEntryTextColor = entryTextColor;
    }

    public void setTextSize(float textSize) {
        mTextSize = textSize;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child instanceof TextView) {
                ((TextView) child).setTextSize(TypedValue.COMPLEX_UNIT_PX, mTextSize);
            }
        }
    }


    public int getTextStyle() {
        return mTextStyle;
    }

    public void setTextStyle(int textStyle) {
        mTextStyle = textStyle;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child instanceof TextView) {
                ((TextView) child).setTypeface(((TextView) child).getTypeface(), mTextStyle);
            }
        }
    }

    public int getTextColor() {
        return mTextColor;
    }

    public void setTextColor(int textColor) {
        mTextColor = textColor;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child instanceof TextView) {
                ((TextView) child).setTextColor(mTextColor);
            }
        }
    }


    public class Adapter extends ArrayAdapter<String> {

        public Adapter(@NonNull Context context, int resource, @NonNull String[] objects) {
            super(context, resource, objects);
        }

        @NonNull
        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            View view = super.getView(position, convertView, parent);
            if (!(view instanceof TextView)) {
                return view;
            }
            TextView textView = (TextView) view;
            if (mTextColor != 0) {
                textView.setTextColor(mTextColor);
            }
            if (mTextSize != -1) {
                textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, mTextSize);
            }
            if (mTextStyle != -1) {
                textView.setTypeface(textView.getTypeface(), mTextStyle);
            }
            return textView;
        }

        @Override
        public View getDropDownView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            View view = super.getDropDownView(position, convertView, parent);
            if (!(view instanceof TextView)) {
                return view;
            }
            TextView textView = (TextView) view;
            if (mEntryTextColor != 0) {
                textView.setTextColor(mEntryTextColor);
            }
            if (mEntryTextSize != -1) {
                textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, mEntryTextSize);
            }
            if (mEntryTextStyle != -1) {
                textView.setTypeface(textView.getTypeface(), mEntryTextStyle);
            }
            return textView;
        }
    }
}
