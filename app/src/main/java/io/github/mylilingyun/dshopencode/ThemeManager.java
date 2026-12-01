package io.github.mylilingyun.dshopencode;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.RadioButton;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.widget.CompoundButtonCompat;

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

    /** "default" keeps each Material generation's own colors (MD You stays dynamic). */
    public static final String PALETTE_DEFAULT = "default";

    private static final String PREFS = "runtime";
    private static final String KEY_MD = "appearance_md";
    private static final String KEY_MODE = "appearance_mode";
    private static final String KEY_SCALE = "appearance_ui_scale";
    private static final String KEY_PALETTE = "appearance_palette";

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
        int overlay = paletteOverlay(palette(activity));
        if (overlay != 0) activity.getTheme().applyStyle(overlay, true);
    }

    /**
     * Material radio/switch widgets resolve different theme roles across MD1,
     * MD2 and MD3 (or clear the M3 tint entirely). Tint them explicitly so the
     * selected palette is consistent on every Material generation.
     */
    public static void applyControlTints(View root) {
        if (root == null) return;
        if (root instanceof RadioButton) {
            CompoundButtonCompat.setButtonTintList((RadioButton) root,
                    controlTintList(root, true));
        } else if (root instanceof SwitchCompat) {
            SwitchCompat sw = (SwitchCompat) root;
            sw.setThumbTintList(controlTintList(root, true));
            sw.setTrackTintList(controlTintList(root, false));
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyControlTints(group.getChildAt(i));
            }
        }
    }

    private static ColorStateList controlTintList(View view, boolean radioOrThumb) {
        int primary = MaterialColors.getColor(view,
                androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5);
        int onSurface = MaterialColors.getColor(view,
                com.google.android.material.R.attr.colorOnSurface, 0xFF000000);
        int checked;
        int unchecked;
        int disabledChecked;
        int disabledUnchecked;
        if (radioOrThumb) {
            checked = primary;
            unchecked = ColorUtils.setAlphaComponent(onSurface, Math.round(0.54f * 255));
            disabledChecked = ColorUtils.setAlphaComponent(primary, Math.round(0.38f * 255));
            disabledUnchecked = ColorUtils.setAlphaComponent(onSurface, Math.round(0.38f * 255));
        } else {
            checked = ColorUtils.setAlphaComponent(primary, Math.round(0.54f * 255));
            unchecked = ColorUtils.setAlphaComponent(onSurface, Math.round(0.12f * 255));
            disabledChecked = ColorUtils.setAlphaComponent(primary, Math.round(0.12f * 255));
            disabledUnchecked = ColorUtils.setAlphaComponent(onSurface, Math.round(0.12f * 255));
        }
        int[][] states = new int[][]{
                {android.R.attr.state_enabled, android.R.attr.state_checked},
                {android.R.attr.state_enabled, -android.R.attr.state_checked},
                {-android.R.attr.state_enabled, android.R.attr.state_checked},
                {-android.R.attr.state_enabled, -android.R.attr.state_checked}
        };
        return new ColorStateList(states,
                new int[]{checked, unchecked, disabledChecked, disabledUnchecked});
    }

    // --------------------------------------------------------- color palettes
    public static List<String> palettes() {
        List<String> list = new ArrayList<>();
        list.add(PALETTE_DEFAULT);
        list.add("indigo");
        list.add("blue");
        list.add("green");
        list.add("purple");
        list.add("orange");
        list.add("cyan");
        list.add("red");
        list.add("slate");
        return list;
    }

    public static String palette(Context context) {
        String saved = prefs(context).getString(KEY_PALETTE, PALETTE_DEFAULT);
        return palettes().contains(saved) ? saved : PALETTE_DEFAULT;
    }

    public static void setPalette(Context context, String palette) {
        if (!palettes().contains(palette)) palette = PALETTE_DEFAULT;
        prefs(context).edit().putString(KEY_PALETTE, palette).apply();
    }

    /** Zero means no overlay: keep the selected Material generation's own colors. */
    public static int paletteOverlay(String palette) {
        switch (palette) {
            case "indigo": return R.style.ThemeOverlay_DSHOC_Palette_Indigo;
            case "blue": return R.style.ThemeOverlay_DSHOC_Palette_Blue;
            case "green": return R.style.ThemeOverlay_DSHOC_Palette_Green;
            case "purple": return R.style.ThemeOverlay_DSHOC_Palette_Purple;
            case "orange": return R.style.ThemeOverlay_DSHOC_Palette_Orange;
            case "cyan": return R.style.ThemeOverlay_DSHOC_Palette_Cyan;
            case "red": return R.style.ThemeOverlay_DSHOC_Palette_Red;
            case "slate": return R.style.ThemeOverlay_DSHOC_Palette_Slate;
            default: return 0;
        }
    }

    public static int paletteColorRes(String palette) {
        switch (palette) {
            case "indigo": return R.color.palette_indigo_primary;
            case "blue": return R.color.palette_blue_primary;
            case "green": return R.color.palette_green_primary;
            case "purple": return R.color.palette_purple_primary;
            case "orange": return R.color.palette_orange_primary;
            case "cyan": return R.color.palette_cyan_primary;
            case "red": return R.color.palette_red_primary;
            case "slate": return R.color.palette_slate_primary;
            default: return R.color.palette_default_swatch;
        }
    }

    public static int paletteOnColorRes(String palette) {
        switch (palette) {
            case "indigo": return R.color.palette_indigo_on_primary;
            case "blue": return R.color.palette_blue_on_primary;
            case "green": return R.color.palette_green_on_primary;
            case "purple": return R.color.palette_purple_on_primary;
            case "orange": return R.color.palette_orange_on_primary;
            case "cyan": return R.color.palette_cyan_on_primary;
            case "red": return R.color.palette_red_on_primary;
            case "slate": return R.color.palette_slate_on_primary;
            default: return R.color.palette_default_on_swatch;
        }
    }

    public static int paletteLabelRes(String palette) {
        switch (palette) {
            case "indigo": return R.string.palette_indigo;
            case "blue": return R.string.palette_blue;
            case "green": return R.string.palette_green;
            case "purple": return R.string.palette_purple;
            case "orange": return R.string.palette_orange;
            case "cyan": return R.string.palette_cyan;
            case "red": return R.string.palette_red;
            case "slate": return R.string.palette_slate;
            default: return R.string.palette_default;
        }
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
