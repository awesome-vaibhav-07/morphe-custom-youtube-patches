package app.vaibhav.extension.youtube;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.Preference;
import android.preference.PreferenceCategory;
import android.preference.PreferenceFragment;
import android.preference.PreferenceScreen;
import android.preference.SwitchPreference;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Adds a "Custom YouTube Patches" section inside Morphe Settings so the user can toggle:
 * <ul>
 *     <li>Sleep timer button in video player (reads/writes Morphe's {@code Settings.SLEEP_TIMER_BUTTON})</li>
 *     <li>Relocate sleep timer beside quality (FHD) icon</li>
 *     <li>Shorts lock at 2x speed (Instagram Reels-style hold &amp; slide-to-lock)</li>
 * </ul>
 */
@SuppressWarnings({"unused", "deprecation"})
public final class CustomSettingsExtension {

    private static final String PREFS_NAME = "vaibhav_morphe_custom_prefs";
    private static final String KEY_CATEGORY = "vaibhav_custom_patches_category";
    private static final String KEY_SLEEP_TIMER_ENABLE = "vaibhav_sleep_timer_button_enable";
    private static final String KEY_SLEEP_TIMER_RELOCATE = "vaibhav_sleep_timer_relocate_fhd";
    private static final String KEY_SHORTS_SPEED_LOCK = "vaibhav_shorts_speed_lock_enabled";

    private static final String MORPHE_UTILS_CLASS = "app.morphe.extension.shared.Utils";
    private static final String MORPHE_SETTINGS_CLASS = "app.morphe.extension.youtube.settings.Settings";
    private static final String SLEEP_TIMER_SETTING_FIELD = "SLEEP_TIMER_BUTTON";

    private static volatile boolean sleepTimerPatchIncluded = false;
    private static volatile boolean shortsSpeedPatchIncluded = false;
    private static volatile Context appContext;

    private CustomSettingsExtension() {
    }

    public static void markSleepTimerPatchIncluded() {
        sleepTimerPatchIncluded = true;
    }

    public static void markShortsSpeedPatchIncluded() {
        shortsSpeedPatchIncluded = true;
    }

    public static boolean isSleepTimerRelocateEnabled() {
        Context ctx = resolveContext();
        if (ctx == null) {
            return true;
        }
        return getPrefs(ctx).getBoolean(KEY_SLEEP_TIMER_RELOCATE, true);
    }

    public static boolean isShortsSpeedPlayEnabled() {
        Context ctx = resolveContext();
        if (ctx == null) {
            return true;
        }
        return getPrefs(ctx).getBoolean(KEY_SHORTS_SPEED_LOCK, true);
    }

    /**
     * Injection point called from {@code YouTubePreferenceFragment.initialize()}.
     */
    public static void injectPreferences(Object fragmentObj) {
        if (!(fragmentObj instanceof PreferenceFragment fragment)) {
            return;
        }
        try {
            PreferenceScreen screen = fragment.getPreferenceScreen();
            Context context = fragment.getActivity();
            if (screen == null || context == null) {
                return;
            }
            appContext = context.getApplicationContext();
            if (screen.findPreference(KEY_CATEGORY) != null) {
                return;
            }

            // Ensure at least one toggle is shown even if called directly.
            boolean showSleep = sleepTimerPatchIncluded;
            boolean showShorts = shortsSpeedPatchIncluded;
            if (!showSleep && !showShorts) {
                showSleep = true;
                showShorts = true;
            }

            PreferenceCategory category = new PreferenceCategory(context);
            category.setKey(KEY_CATEGORY);
            category.setTitle("Custom YouTube Patches");
            category.setOrder(0);
            screen.addPreference(category);

            if (showSleep) {
                addSleepTimerEnableSwitch(context, category);
                addSleepTimerRelocateSwitch(context, category);
            }

            if (showShorts) {
                addShortsSpeedLockSwitch(context, category);
            }
        } catch (Throwable ignored) {
            // Safe no-op on incompatible settings layouts.
        }
    }

    private static void addSleepTimerEnableSwitch(Context context, PreferenceCategory category) {
        SwitchPreference pref = new SwitchPreference(context);
        pref.setKey(KEY_SLEEP_TIMER_ENABLE);
        pref.setTitle("Sleep timer button");
        pref.setSummaryOn("Enabled in video player (restart YouTube to apply)");
        pref.setSummaryOff("Hidden from video player (restart YouTube to apply)");
        pref.setPersistent(false);
        pref.setChecked(getMorpheSleepTimerButtonEnabled(context));

        pref.setOnPreferenceChangeListener((Preference p, Object newValue) -> {
            boolean enabled = Boolean.TRUE.equals(newValue);
            setMorpheSleepTimerButtonEnabled(context, enabled);
            showRestartToast(context);
            return true;
        });

        category.addPreference(pref);
    }

    private static void addSleepTimerRelocateSwitch(Context context, PreferenceCategory category) {
        SharedPreferences prefs = getPrefs(context);
        SwitchPreference pref = new SwitchPreference(context);
        pref.setKey(KEY_SLEEP_TIMER_RELOCATE);
        pref.setTitle("Sleep timer beside quality (FHD)");
        pref.setSummaryOn("Placed beside the FHD icon at bottom right (restart to apply)");
        pref.setSummaryOff("Kept in Morphe default top bar position (restart to apply)");
        pref.setPersistent(false);
        pref.setChecked(prefs.getBoolean(KEY_SLEEP_TIMER_RELOCATE, true));

        pref.setOnPreferenceChangeListener((Preference p, Object newValue) -> {
            boolean enabled = Boolean.TRUE.equals(newValue);
            prefs.edit().putBoolean(KEY_SLEEP_TIMER_RELOCATE, enabled).apply();
            showRestartToast(context);
            return true;
        });

        category.addPreference(pref);
    }

    private static void addShortsSpeedLockSwitch(Context context, PreferenceCategory category) {
        SharedPreferences prefs = getPrefs(context);
        SwitchPreference pref = new SwitchPreference(context);
        pref.setKey(KEY_SHORTS_SPEED_LOCK);
        pref.setTitle("Shorts lock at 2\u00D7 speed");
        pref.setSummaryOn("Hold left/right edge for 2\u00D7 speed and slide to lock (Instagram Reels style)");
        pref.setSummaryOff("Disabled");
        pref.setPersistent(false);
        pref.setChecked(prefs.getBoolean(KEY_SHORTS_SPEED_LOCK, true));

        pref.setOnPreferenceChangeListener((Preference p, Object newValue) -> {
            boolean enabled = Boolean.TRUE.equals(newValue);
            prefs.edit().putBoolean(KEY_SHORTS_SPEED_LOCK, enabled).apply();
            if (!enabled) {
                ShortsSpeedPlayExtension.resetIfDisabled();
            }
            return true;
        });

        category.addPreference(pref);
    }

    private static boolean getMorpheSleepTimerButtonEnabled(Context context) {
        try {
            Object setting = getMorpheSleepTimerSetting();
            if (setting != null) {
                Method get = setting.getClass().getMethod("get");
                Object value = get.invoke(setting);
                if (value instanceof Boolean b) {
                    return b;
                }
            }
        } catch (Throwable ignored) {
        }
        return getPrefs(context).getBoolean(KEY_SLEEP_TIMER_ENABLE, false);
    }

    private static void setMorpheSleepTimerButtonEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_SLEEP_TIMER_ENABLE, enabled).apply();
        try {
            Object setting = getMorpheSleepTimerSetting();
            if (setting != null) {
                Method save = setting.getClass().getMethod("save", Object.class);
                save.invoke(setting, Boolean.valueOf(enabled));
                // Force-flush preferences when enabled in case in-memory value matched before persistence.
                if (enabled) {
                    Method saveToPrefs = setting.getClass().getMethod("saveToPreferences");
                    saveToPrefs.invoke(setting);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static boolean isMorpheSleepTimerButtonEnabled() {
        try {
            Object setting = getMorpheSleepTimerSetting();
            if (setting != null) {
                try {
                    Method isAvailable = setting.getClass().getMethod("isAvailable");
                    Object avail = isAvailable.invoke(setting);
                    if (avail instanceof Boolean b && !b) {
                        return false;
                    }
                } catch (Throwable ignored) {
                }
                Method get = setting.getClass().getMethod("get");
                Object value = get.invoke(setting);
                if (value instanceof Boolean b) {
                    return b;
                }
            }
        } catch (Throwable ignored) {
        }
        Context ctx = resolveContext();
        return ctx != null && getPrefs(ctx).getBoolean(KEY_SLEEP_TIMER_ENABLE, false);
    }

    private static Object getMorpheSleepTimerSetting() {
        try {
            Class<?> settingsClass = Class.forName(MORPHE_SETTINGS_CLASS);
            Field field = settingsClass.getField(SLEEP_TIMER_SETTING_FIELD);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    static Context resolveAppContext() {
        return resolveContext();
    }

    private static Context resolveContext() {
        Context cached = appContext;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> utils = Class.forName(MORPHE_UTILS_CLASS);
            Method getContext = utils.getMethod("getContext");
            Object res = getContext.invoke(null);
            if (res instanceof Context ctx) {
                appContext = ctx.getApplicationContext();
                return appContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void showRestartToast(Context context) {
        try {
            Toast.makeText(context, "Restart YouTube to apply", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }
}
