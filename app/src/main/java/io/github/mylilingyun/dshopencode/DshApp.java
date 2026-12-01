package io.github.mylilingyun.dshopencode;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;

/** Applies the persisted light/dark choice before any activity is created. */
public final class DshApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        AppCompatDelegate.setDefaultNightMode(ThemeManager.nightMode(this));
    }
}
