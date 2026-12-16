package com.stardust.autojs.core.ui.widget;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBarDrawerToggle;
import androidx.appcompat.widget.Toolbar;
import androidx.drawerlayout.widget.DrawerLayout;

import com.stardust.autojs.R;

public class JsToolbar extends Toolbar {

    // AppCompat's getters are package-private. Capture the actual children when Toolbar
    // adds them, including calls from its constructor. Matching text would confuse a
    // title and subtitle with the same label, or a script's own TextView.
    @Nullable private TextView titleView;
    @Nullable private TextView subtitleView;

    public JsToolbar(Context context) {
        super(context);
    }

    public JsToolbar(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public JsToolbar(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    public void setTitle(@Nullable CharSequence title) {
        int before = getChildCount();
        super.setTitle(title);
        if (getChildCount() > before) titleView = addedLabel(before);
    }

    @Override
    public void setSubtitle(@Nullable CharSequence subtitle) {
        int before = getChildCount();
        super.setSubtitle(subtitle);
        if (getChildCount() > before) subtitleView = addedLabel(before);
    }

    @Nullable
    private TextView addedLabel(int index) {
        View child = getChildAt(index);
        return child instanceof TextView ? (TextView) child : null;
    }

    @Keep
    @Nullable
    public TextView getTitleTextView() {
        return titleView;
    }

    @Keep
    @Nullable
    public TextView getSubtitleTextView() {
        return subtitleView;
    }

    public void setupWithDrawer(DrawerLayout drawerLayout) {
        ActionBarDrawerToggle drawerToggle = new ActionBarDrawerToggle(getActivity(), drawerLayout, this, R.string.text_drawer_open,
                R.string.text_drawer_close);
        drawerToggle.syncState();
        drawerLayout.addDrawerListener(drawerToggle);
    }

    private Activity getActivity() {
        Context context = getContext();
        while (!(context instanceof Activity)) {
            if (context instanceof ContextWrapper) {
                context = ((ContextWrapper) context).getBaseContext();
            } else {
                return null;
            }
        }
        return (Activity) context;
    }
}
