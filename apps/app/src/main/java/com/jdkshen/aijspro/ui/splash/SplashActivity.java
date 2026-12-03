package com.jdkshen.aijspro.ui.splash;

import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.animation.AnimationUtils;
import android.widget.TextView;
import androidx.annotation.Nullable;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.ui.BaseActivity;

/**
 * Created by Stardust on 2017/7/7.
 *
 * FusionIDE 品牌启动屏（2026-11-22）：固定深色品牌渐变 + 居中 Logo + 版本号，
 * 淡入/轻微缩放动画；不随浅色主题变成白底（品牌屏）。
 */
public class SplashActivity extends BaseActivity {

    private static final String LOG_TAG = SplashActivity.class.getSimpleName();
    /** 品牌动画播完再进 Flutter 首屏，太短会看到跳帧；太长拖慢冷启动。 */
    private static final long INIT_TIMEOUT = 1100;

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
        syncStatusBarWithSplashSurface();
        init();
        mHandler.postDelayed(SplashActivity.this::enterNextActivity, INIT_TIMEOUT);
    }

    /** 启动屏是固定深色品牌屏：状态栏/导航栏同步深底浅色图标，不跟主题走。 */
    private void syncStatusBarWithSplashSurface() {
        android.view.Window window = getWindow();
        window.setStatusBarColor(0xFF080D1B);
        window.setNavigationBarColor(0xFF080D1B);
        window.getDecorView().setSystemUiVisibility(0);
    }

    private void init() {
        setContentView(R.layout.activity_splash);
        mHandler = new Handler();
        findViewById(R.id.logo).startAnimation(
                AnimationUtils.loadAnimation(this, R.anim.splash_logo_in));
        animate(R.id.splash_title, 120);
        animate(R.id.splash_tagline, 220);
        TextView version = findViewById(R.id.splash_version);
        version.setText("v" + currentVersionName());
        version.startAnimation(AnimationUtils.loadAnimation(this, R.anim.splash_fade_in));
    }

    private void animate(int id, long delayMs) {
        View view = findViewById(id);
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
        // task-177「去掉 Miuix，统一 Flutter 界面」：唯一界面线，冷启动无条件直达 Flutter
        // 玻璃界面，不再按开关回退 MainActivity/Miuix 主界面。
        // 类名用字符串是为了让 main 源集不编译依赖只在 -PflutterPoc 调试源集里存在的
        // GlassFlutterActivity；缺少 Flutter 源集的构建给明确提示，而不是回到 Miuix。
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
