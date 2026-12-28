package com.jdkshen.aijspro.ui.splash;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.AnimationUtils;
import android.widget.TextView;
import androidx.annotation.Nullable;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.theme.HostUiAppearance;
import com.jdkshen.aijspro.ui.BaseActivity;

/** Keep the logo, window and system bars on the same surface as the first Flutter frame. */
public class SplashActivity extends BaseActivity {

    private static final String LOG_TAG = SplashActivity.class.getSimpleName();
    private static final long INIT_TIMEOUT = 400;

    private boolean mAlreadyEnterNextActivity = false;
    private boolean mPaused;
    private Handler mHandler;

    @Override
    protected boolean shouldApplyThemeColorToStatusBar() {
        return false;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppThemePalette palette = AppThemeRepository.get(this).getPalette();
        HostUiAppearance.apply(getWindow(), palette.isDark);
        init(palette);
        mHandler.postDelayed(SplashActivity.this::enterNextActivity, INIT_TIMEOUT);
    }

    private void init(AppThemePalette palette) {
        setContentView(R.layout.activity_splash);
        mHandler = new Handler(Looper.getMainLooper());
        // Explicit app mode can differ from the system resource qualifier on older Android.
        TextView title = findViewById(R.id.splash_title);
        TextView tagline = findViewById(R.id.splash_tagline);
        TextView version = findViewById(R.id.splash_version);
        int secondary = palette.isDark ? palette.textSecondary : palette.iconPrimary;
        title.setTextColor(palette.textPrimary);
        tagline.setTextColor(secondary);
        version.setTextColor(secondary);
        findViewById(R.id.logo).startAnimation(
                AnimationUtils.loadAnimation(this, R.anim.splash_logo_in));
        animate(title, 40);
        animate(tagline, 80);
        version.setText(getString(R.string.host_version, currentVersionName()));
        version.startAnimation(AnimationUtils.loadAnimation(this, R.anim.splash_fade_in));
    }

    private void animate(View view, long delayMs) {
        android.view.animation.Animation animation =
                AnimationUtils.loadAnimation(this, R.anim.splash_fade_in);
        animation.setStartOffset(delayMs);
        view.startAnimation(animation);
    }

    private String currentVersionName() {
        try {
            android.content.pm.PackageInfo info = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Throwable ignored) {
            return "";
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mPaused = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mPaused) {
            mPaused = false;
            enterNextActivity();
        }
    }

    @Override protected void onDestroy() {
        if (mHandler != null) mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    void enterNextActivity() {
        if (mAlreadyEnterNextActivity)
            return;
        if (mPaused) {
            return;
        }
        mAlreadyEnterNextActivity = true;
        // The Flutter workspace is supplied by the Flutter-enabled source set.
        android.content.Intent next = new android.content.Intent().setClassName(this,
                "com.jdkshen.aijspro.flutterpoc.GlassFlutterActivity");
        try {
            startActivity(next);
        } catch (android.content.ActivityNotFoundException e) {
            // 不带 -PflutterPoc=true 的构建没有 Flutter 源集：明确告知，不留空白 Splash。
            android.widget.Toast.makeText(this,
                    "当前构建未包含 Flutter 界面（需要 -PflutterPoc=true）",
                    android.widget.Toast.LENGTH_LONG).show();
        }
        finish();
    }

}
