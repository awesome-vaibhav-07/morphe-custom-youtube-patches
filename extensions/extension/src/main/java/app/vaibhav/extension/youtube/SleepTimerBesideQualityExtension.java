package app.vaibhav.extension.youtube;

import android.content.Context;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Ensures the Morphe Sleep Timer button always has a valid drawable icon on every device/version
 * and relocates it from the top player controls bar to immediately beside the quality (FHD) icon.
 */
@SuppressWarnings("unused")
public final class SleepTimerBesideQualityExtension {

    private static final String TAG = "MorpheSleepTimer";
    private static final String PLAYER_BUTTON_CLASS =
            "app.morphe.extension.youtube.videoplayer.PlayerButton";
    private static final String PLAYER_BUTTONS_LAYOUT_CLASS =
            "app.morphe.extension.youtube.videoplayer.PlayerButtonsLayout";
    private static final String PLAYER_ICONS_CLASS =
            "app.morphe.extension.youtube.videoplayer.PlayerIcons";
    private static final String PLAYER_OVERLAY_BUTTON_CLASS =
            "app.morphe.extension.youtube.videoplayer.PlayerOverlayButton";
    private static final String SLEEP_TIMER_BUTTON_CLASS =
            "app.morphe.extension.youtube.videoplayer.SleepTimerButton";
    private static final String SLEEP_TIMER_ENUM = "SLEEP_TIMER";
    private static final String VIDEO_QUALITY_ENUM = "VIDEO_QUALITY";

    private static final String[] FALLBACK_ICON_NAMES = {
            "morphe_sleep_timer_button_fluent",
            "morphe_sleep_timer_button_ionicons",
            "morphe_sleep_timer_button_phosphor",
            "morphe_sleep_timer_button_phosphor_light",
            "morphe_sleep_timer_button_sharp",
            "yt_outline_moon_z_vd_theme_24",
            "yt_outline_experimental_sleep_timer_vd_theme_24",
            "yt_outline_clock_black_24",
            "yt_outline_experimental_clock_vd_theme_24"
    };

    private SleepTimerBesideQualityExtension() {
    }

    /**
     * Injection point called at the start of {@code SleepTimerButton.initializeTopButton(View)}.
     * Prevents {@code Resources$NotFoundException} when a device/YouTube build is missing the
     * selected sleep timer drawable variant (which otherwise silently hides the button).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void ensureSleepTimerIconFallback(View controlsView) {
        Context context = controlsView != null
                ? controlsView.getContext()
                : CustomSettingsExtension.resolveAppContext();
        if (context == null) {
            return;
        }
        try {
            Class<? extends Enum> buttonEnum =
                    (Class<? extends Enum>) Class.forName(PLAYER_BUTTON_CLASS);
            Enum<?> sleepTimer = Enum.valueOf(buttonEnum, SLEEP_TIMER_ENUM);

            Method getIconName = buttonEnum.getMethod("getIconName");
            Object resolvedObj = getIconName.invoke(sleepTimer);
            String resolvedName = resolvedObj instanceof String s ? s : null;

            if (resolvedName != null && drawableExists(context, resolvedName)) {
                return;
            }

            // Current icon drawable is missing on this APK/device — pick the first valid fallback.
            String fallback = findFirstExistingDrawable(context);
            if (fallback == null) {
                return;
            }

            // Clear app icon overrides so getIconName() routes through PlayerIcons.name(String),
            // which reads directly from PlayerIcons.names where we pin our verified drawable.
            setFieldIfPresent(buttonEnum, sleepTimer, "appRegularIcon", null);
            setFieldIfPresent(buttonEnum, sleepTimer, "appBoldIcon", null);
            setFieldIfPresent(buttonEnum, sleepTimer, "iconBaseName", fallback);

            // Clear cached missing name in PlayerIcons.names and pin our valid fallback.
            try {
                Class<?> playerIconsClass = Class.forName(PLAYER_ICONS_CLASS);
                Field namesField = playerIconsClass.getDeclaredField("names");
                namesField.setAccessible(true);
                Object mapObj = namesField.get(null);
                if (mapObj instanceof Map namesMap) {
                    if (resolvedName != null) {
                        namesMap.remove(resolvedName);
                    }
                    namesMap.put(fallback, fallback);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
            // Safe no-op on incompatible Morphe versions.
        }
    }

    /**
     * Injection point called right before {@code PlayerButtonsLayout.load()} returns.
     *
     * @param layout Loaded {@code PlayerButtonsLayout} instance.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void relocateSleepTimer(Object layout) {
        if (layout == null) {
            return;
        }
        // Always ensure icon fallback runs even if relocation is toggled off.
        ensureSleepTimerIconFallback(null);

        if (!CustomSettingsExtension.isSleepTimerRelocateEnabled()) {
            return;
        }
        try {
            Class<? extends Enum> buttonEnum =
                    (Class<? extends Enum>) Class.forName(PLAYER_BUTTON_CLASS);
            Enum<?> sleepTimer = Enum.valueOf(buttonEnum, SLEEP_TIMER_ENUM);
            Enum<?> videoQuality = Enum.valueOf(buttonEnum, VIDEO_QUALITY_ENUM);

            // In PlayerButtonsLayout, the bottom list is ordered left-to-right.
            // PlayerOverlayButton places items right-to-left starting next to the fullscreen icon,
            // so moving SLEEP_TIMER before VIDEO_QUALITY positions it immediately to the left of FHD.
            Method moveMethod = layout.getClass().getMethod("move", buttonEnum, boolean.class, buttonEnum);
            moveMethod.invoke(layout, sleepTimer, false, videoQuality);
        } catch (Throwable t) {
            Log.w(TAG, "relocateSleepTimer failed", t);
        }
    }

    /**
     * Injection point called inside {@code PlayerOverlayButton.initializeButton(View)} right before
     * it returns. Guarantees the sleep timer button is attached directly beside the quality (FHD)
     * icon even when {@code PlayerTopButtons.takeBottomButtons()} misses it (e.g. layout hierarchy
     * changes, {@code findControls()} returning null, or {@code Lnzs.D()} running after {@code Loaj.a()}).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void initializeBottomButton(View sourceButton) {
        if (sourceButton == null || !CustomSettingsExtension.isSleepTimerRelocateEnabled()) {
            return;
        }
        if (!CustomSettingsExtension.isMorpheSleepTimerButtonEnabled()) {
            return;
        }
        Context context = sourceButton.getContext();
        if (context == null) {
            return;
        }
        try {
            Class<? extends Enum> buttonEnum =
                    (Class<? extends Enum>) Class.forName(PLAYER_BUTTON_CLASS);
            Enum<?> sleepTimer = Enum.valueOf(buttonEnum, SLEEP_TIMER_ENUM);

            Class<?> overlayClass = Class.forName(PLAYER_OVERLAY_BUTTON_CLASS);

            // Avoid adding a duplicate if PlayerTopButtons.takeBottomButtons() already placed it.
            if (isControllerRegistered(overlayClass, sourceButton, sleepTimer)) {
                return;
            }

            // Ensure layout marks SLEEP_TIMER as bottom (before VIDEO_QUALITY) so placeButton()
            // does not bounce it back to the top bar.
            ensureCurrentLayoutRelocated(buttonEnum, sleepTimer);

            // Guarantee a valid drawable icon name before calling addButton().
            ensureSleepTimerIconFallback(sourceButton);
            String iconName = resolveSleepTimerIconName(buttonEnum, sleepTimer, context);
            if (iconName == null) {
                Log.w(TAG, "initializeBottomButton skipped: no sleep timer drawable found");
                return;
            }

            Class<?> sleepTimerButtonClass = Class.forName(SLEEP_TIMER_BUTTON_CLASS);
            Method openSleepTimer = sleepTimerButtonClass.getDeclaredMethod("openSleepTimer");
            openSleepTimer.setAccessible(true);

            BooleanSupplier isEnabled = CustomSettingsExtension::isMorpheSleepTimerButtonEnabled;
            View.OnClickListener onClick = v -> {
                try {
                    openSleepTimer.invoke(null);
                } catch (Throwable t) {
                    Log.w(TAG, "openSleepTimer failed", t);
                }
            };

            Method addButton = overlayClass.getMethod(
                    "addButton",
                    View.class,
                    buttonEnum,
                    String.class,
                    BooleanSupplier.class,
                    View.OnClickListener.class,
                    View.OnLongClickListener.class
            );
            addButton.invoke(null, sourceButton, sleepTimer, iconName, isEnabled, onClick, null);
        } catch (Throwable t) {
            Log.w(TAG, "initializeBottomButton failed", t);
        }
    }

    private static boolean isControllerRegistered(
            Class<?> overlayClass,
            View sourceButton,
            Enum<?> targetId
    ) {
        try {
            Field controllersField = overlayClass.getDeclaredField("buttonControllers");
            controllersField.setAccessible(true);
            Object listObj = controllersField.get(null);
            if (!(listObj instanceof List<?> controllers)) {
                return false;
            }
            for (Object controller : controllers) {
                if (controller == null) {
                    continue;
                }
                Class<?> ctrlClass = controller.getClass();
                Field idField = ctrlClass.getDeclaredField("id");
                idField.setAccessible(true);
                if (!targetId.equals(idField.get(controller))) {
                    continue;
                }
                Field sourceRefField = ctrlClass.getDeclaredField("sourceRef");
                sourceRefField.setAccessible(true);
                Object refObj = sourceRefField.get(controller);
                if (refObj instanceof WeakReference<?> ref && ref.get() == sourceButton) {
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "isControllerRegistered check failed", t);
        }
        return false;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void ensureCurrentLayoutRelocated(Class<? extends Enum> buttonEnum, Enum<?> sleepTimer) {
        try {
            Class<?> layoutClass = Class.forName(PLAYER_BUTTONS_LAYOUT_CLASS);
            Field currentField = layoutClass.getDeclaredField("CURRENT");
            currentField.setAccessible(true);
            Object current = currentField.get(null);
            if (current == null) {
                return;
            }
            Method isTop = layoutClass.getMethod("isTop", buttonEnum);
            Object topResult = isTop.invoke(current, sleepTimer);
            if (Boolean.TRUE.equals(topResult)) {
                Enum<?> videoQuality = Enum.valueOf(buttonEnum, VIDEO_QUALITY_ENUM);
                Method moveMethod = layoutClass.getMethod("move", buttonEnum, boolean.class, buttonEnum);
                moveMethod.invoke(current, sleepTimer, false, videoQuality);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String resolveSleepTimerIconName(
            Class<?> buttonEnum,
            Enum<?> sleepTimer,
            Context context
    ) {
        try {
            Method getIconName = buttonEnum.getMethod("getIconName");
            Object resolvedObj = getIconName.invoke(sleepTimer);
            if (resolvedObj instanceof String s && drawableExists(context, s)) {
                return s;
            }
        } catch (Throwable ignored) {
        }
        return findFirstExistingDrawable(context);
    }

    private static String findFirstExistingDrawable(Context context) {
        for (String candidate : FALLBACK_ICON_NAMES) {
            if (drawableExists(context, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean drawableExists(Context context, String name) {
        try {
            return context.getResources()
                    .getIdentifier(name, "drawable", context.getPackageName()) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void setFieldIfPresent(Class<?> cls, Object instance, String fieldName, Object value) {
        try {
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(instance, value);
        } catch (Throwable ignored) {
        }
    }
}
