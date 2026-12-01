package io.github.mylilingyun.dshopencode;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.view.Window;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/**
 * Material generation selection. Support is detected on every process start
 * (never read from config): MD1, MD2 and MD3 are always available, MD You needs
 * the platform dynamic-color capability.
 */
public final class ThemeManager {
    public static final int MD2 = 0;
    public static final int MD3 = 1;
    public static final int MDYOU = 2;
    public static final int MD3_EXPRESSIVE = 3;
    /** Kept at 4 so existing persisted MD2/MD3/MD You values keep their meaning. */
    public static final int MD1 = 4;

    public static final String MODE_SYSTEM = "system";
    public static final String MODE_LIGHT = "light";
    public static final String MODE_DARK = "dark";

    private static final String PREFS = "runtime";
    private static final String KEY_MD = "appearance_md";
    private static final String KEY_MODE = "appearance_mode";
    private static final String KEY_SCALE = "appearance_ui_scale";

    private static volatile List<Integer> cachedSupport;

    private ThemeManager() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Detected each launch; MD You is only offered when the OS supports it. */
    public static List<Integer> supported(Context context) {
        List<Integer> cached = cachedSupport;
        if (cached != null) return cached;
        List<Integer> list = new ArrayList<>();
        list.add(MD1);
        list.add(MD2);
        list.add(MD3);
        boolean dynamic = false;
        try {
            dynamic = DynamicColors.isDynamicColorAvailable();
        } catch (Throwable ignored) { }
        if (dynamic) list.add(MDYOU);
        // Material 3 Expressive is the Android 16 design generation; it also
        // needs dynamic color so the "highest" option stays coherent.
        if (dynamic && Build.VERSION.SDK_INT >= 36) list.add(MD3_EXPRESSIVE);
        cachedSupport = list;
        return list;
    }

    public static int highest(Context context) {
        List<Integer> list = supported(context);
        return list.get(list.size() - 1);
    }

    public static int selected(Context context) {
        int saved = prefs(context).getInt(KEY_MD, -1);
        if (supported(context).contains(saved)) return saved;
        int fallback = highest(context);
        prefs(context).edit().putInt(KEY_MD, fallback).apply();
        return fallback;
    }

    public static void setSelected(Context context, int md) {
        if (!supported(context).contains(md)) md = highest(context);
        prefs(context).edit().putInt(KEY_MD, md).apply();
    }

    public static String mode(Context context) {
        String m = prefs(context).getString(KEY_MODE, MODE_SYSTEM);
        if (MODE_LIGHT.equals(m) || MODE_DARK.equals(m) || MODE_SYSTEM.equals(m)) return m;
        return MODE_SYSTEM;
    }

    public static void setMode(Context context, String mode) {
        prefs(context).edit().putString(KEY_MODE, mode).apply();
    }

    public static int nightMode(Context context) {
        switch (mode(context)) {
            case MODE_LIGHT: return AppCompatDelegate.MODE_NIGHT_NO;
            case MODE_DARK: return AppCompatDelegate.MODE_NIGHT_YES;
            default: return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        }
    }

    public static void apply(android.app.Activity activity) {
        activity.setTheme(themeRes(selected(activity)));
    }

    // ------------------------------------------------------------ UI scale
    public static float uiScale(Context context) {
        float s = prefs(context).getFloat(KEY_SCALE, 1f);
        if (s < 0.8f || s > 1.3f) s = 1f;
        return s;
    }

    public static void setUiScale(Context context, float scale) {
        if (scale < 0.8f) scale = 0.8f;
        if (scale > 1.3f) scale = 1.3f;
        prefs(context).edit().putFloat(KEY_SCALE, scale).apply();
    }

    /** Scale dp/sp globally by overriding the configuration density. */
    public static Context wrap(Context base) {
        float scale = uiScale(base);
        if (Math.abs(scale - 1f) < 0.001f) return base;
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.densityDpi = Math.max(72, Math.round(config.densityDpi * scale));
        return base.createConfigurationContext(config);
    }

    /** Match the system bars to the current Material surface/theme. */
    public static void applyBars(Activity activity) {
        Window window = activity.getWindow();
        int fallback = isNight(activity) ? 0xFF121318 : 0xFFF7F8FA;
        int surface = fallback;
        try {
            surface = MaterialColors.getColor(activity,
                    com.google.android.material.R.attr.colorSurface, fallback);
        } catch (Throwable ignored) { }
        window.setStatusBarColor(surface);
        window.setNavigationBarColor(surface);
        if (Build.VERSION.SDK_INT >= 28) window.setNavigationBarDividerColor(surface);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        boolean light = !isNight(activity);
        controller.setAppearanceLightStatusBars(light);
        controller.setAppearanceLightNavigationBars(light);
    }

    private static boolean isNight(Context context) {
        return (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int themeRes(int md) {
        switch (md) {
            case MD1: return R.style.Theme_DSHOC_MD1;
            case MD2: return R.style.Theme_DSHOC_MD2;
            case MDYOU: return R.style.Theme_DSHOC_MDYou;
            case MD3_EXPRESSIVE: return R.style.Theme_DSHOC_MD3Expressive;
            default: return R.style.Theme_DSHOC_MD3;
        }
    }

    public static String label(int md) {
        switch (md) {
            case MD1: return "MD1";
            case MD2: return "MD2";
            case MDYOU: return "MD You";
            case MD3_EXPRESSIVE: return "MD3 Expressive";
            default: return "MD3";
        }
    }

    public static String describe(int md) {
        switch (md) {
            case MD1: return "Material Design 1（AppCompat 外观）";
            case MD2: return "Material Design 2";
            case MDYOU: return "Material 3 + 动态取色（Android 12+）";
            case MD3_EXPRESSIVE: return "Material 3 Expressive + 动态取色（Android 16+）";
            default: return "Material Design 3";
        }
    }
}
