package com.jdkshen.aijspro.ui.edit.theme;

import android.content.Context;

import com.jdkshen.aijspro.Pref;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.reactivex.Observable;
import io.reactivex.schedulers.Schedulers;

/**
 * Created by Stardust on 2018/2/22.
 */

public class Themes {


    private static final String ASSETS_THEMES_PATH = "editor/theme";
    private static final String DEFAULT_THEME = "Quiet Light";
    private static final String DARK_THEME = "Dark (Visual Studio)";

    private static volatile List<Theme> sThemes;

    public static Observable<List<Theme>> getAllThemes(Context context) {
        List<Theme> cached = sThemes;
        if (cached != null) return Observable.just(cached);
        android.content.res.AssetManager assets = context.getAssets();
        return Observable.fromCallable(() -> loadThemes(assets)).subscribeOn(Schedulers.io());
    }

    private static synchronized List<Theme> loadThemes(android.content.res.AssetManager assets) throws IOException {
        if (sThemes != null) return sThemes;
        String[] files = assets.list(ASSETS_THEMES_PATH);
        if (files == null || files.length == 0) throw new IOException("未找到编辑器主题");
        List<Theme> themes = new ArrayList<>();
        for (String file : files) {
            try (InputStreamReader reader = new InputStreamReader(
                    assets.open(ASSETS_THEMES_PATH + "/" + file), java.nio.charset.StandardCharsets.UTF_8)) {
                Theme theme = Theme.fromJson(reader);
                if (theme != null) themes.add(theme);
            }
        }
        if (themes.isEmpty()) throw new IOException("没有可用的编辑器主题");
        sThemes = Collections.unmodifiableList(themes);
        return sThemes;
    }

    public static Observable<Theme> getDefault(Context context) {
        return getAllThemes(context).map(themes -> {
            for (Theme theme : themes) {
                if (DEFAULT_THEME.equals(theme.getName())) return theme;
            }
            return themes.get(0);
        });
    }

    public static Observable<Theme> getCurrent(Context context) {
        String currentTheme = com.jdkshen.aijspro.theme.AppThemeRepository.get(context).isDark()
                ? DARK_THEME : Pref.getCurrentTheme();
        if (currentTheme == null)
            return getDefault(context);
        return getAllThemes(context)
                .map(themes -> {
                    for (Theme theme : themes) {
                        if (currentTheme.equals(theme.getName()))
                            return theme;
                    }
                    return themes.get(0);
                });
    }

    public static void setCurrent(String name) {
        Pref.setCurrentTheme(name);
    }
}
