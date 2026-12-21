package app.vaibhav.extension.youtube;

import java.lang.reflect.Method;

/**
 * Relocates the Morphe Sleep Timer button from the top player controls bar
 * to the bottom overlay bar, immediately beside the video quality (FHD) button.
 */
@SuppressWarnings("unused")
public final class SleepTimerBesideQualityExtension {

    private static final String PLAYER_BUTTON_CLASS =
            "app.morphe.extension.youtube.videoplayer.PlayerButton";
    private static final String SLEEP_TIMER_ENUM = "SLEEP_TIMER";
    private static final String VIDEO_QUALITY_ENUM = "VIDEO_QUALITY";

    private SleepTimerBesideQualityExtension() {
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
        } catch (Throwable ignored) {
            // Safe no-op if a different Morphe extension version lacks PlayerButtonsLayout/SLEEP_TIMER.
        }
    }
}
