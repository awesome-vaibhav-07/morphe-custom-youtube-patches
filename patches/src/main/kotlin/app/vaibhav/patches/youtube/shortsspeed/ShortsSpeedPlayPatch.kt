package app.vaibhav.patches.youtube.shortsspeed

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.vaibhav.patches.youtube.settings.CUSTOM_SETTINGS_EXTENSION_CLASS
import app.vaibhav.patches.youtube.settings.YouTubePreferenceFragmentInitializeFingerprint
import app.vaibhav.patches.youtube.settings.customSettingsHookPatch

private const val EXTENSION_CLASS =
    "Lapp/vaibhav/extension/youtube/ShortsSpeedPlayExtension;"

@Suppress("unused")
val shortsSpeedPlayPatch = patch(
    name = "Shorts speed play",
    description = "Adds official Instagram Reels-style 2x speed with slide down to lock and slide down for normal speed in YouTube Shorts (universal versions).",
    default = false
) {
    dependsOn(customSettingsHookPatch)

    extendWith("extensions/extension.mpe")

    execute {
        ShortsPlayerStateSetOpenFingerprint.method.addInstruction(
            0,
            "invoke-static { p0 }, $EXTENSION_CLASS->onShortsStateChanged(Z)V"
        )

        // Mark this patch active immediately when Morphe Settings initializes (even before opening Shorts).
        YouTubePreferenceFragmentInitializeFingerprint.method.addInstruction(
            0,
            "invoke-static {}, $CUSTOM_SETTINGS_EXTENSION_CLASS->markShortsSpeedPatchIncluded()V"
        )
    }
}
