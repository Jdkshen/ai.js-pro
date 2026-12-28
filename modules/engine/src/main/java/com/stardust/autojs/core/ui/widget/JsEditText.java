package com.stardust.autojs.core.ui.widget;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import androidx.annotation.RequiresApi;
import android.util.AttributeSet;
import android.widget.EditText;

/**
 * Created by Stardust on 2017/5/15.
 */

@SuppressLint("AppCompatCustomView")
public class JsEditText extends EditText {
    private boolean hostedWrite;

    // Android TextView can notify AutofillManager even for IMPORTANT_FOR_AUTOFILL_NO.
    // Limit the override to this synchronous write, including reentrant TextWatchers.
    @Override
    @RequiresApi(api = Build.VERSION_CODES.O)
    public int getAutofillType() {
        return hostedWrite ? AUTOFILL_TYPE_NONE : super.getAutofillType();
    }

    public void setHostedText(CharSequence value) {
        boolean previous = hostedWrite;
        hostedWrite = true;
        try {
            setText(value);
            setSelection(length());
        } finally {
            hostedWrite = previous;
        }
    }

    public JsEditText(Context context) {
        super(context);
    }

    public JsEditText(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public JsEditText(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    public JsEditText(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
    }

    public String text() {
        return getText().toString();
    }

    public void text(CharSequence text) {
        setText(text);
    }

}
