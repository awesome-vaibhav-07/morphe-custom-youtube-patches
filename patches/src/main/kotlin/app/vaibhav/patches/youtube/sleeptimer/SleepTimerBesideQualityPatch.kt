package app.vaibhav.patches.youtube.sleeptimer

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.vaibhav.patches.youtube.settings.CUSTOM_SETTINGS_EXTENSION_CLASS
import app.vaibhav.patches.youtube.settings.YouTubePreferenceFragmentInitializeFingerprint
import app.vaibhav.patches.youtube.settings.customSettingsHookPatch
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val EXTENSION_CLASS =
    "Lapp/vaibhav/extension/youtube/SleepTimerBesideQualityExtension;"

@Suppress("unused")
val sleepTimerBesideQualityPatch = patch(
    name = "Sleep timer beside quality",
    description = "Adds a Morphe Settings toggle for the sleep timer button and relocates it beside the quality (FHD) icon in the video player (universal versions).",
    default = false
) {
    dependsOn(customSettingsHookPatch)

    extendWith("extensions/extension.mpe")

    execute {
        val returnMatch = PlayerButtonsLayoutLoadFingerprint.instructionMatches.last()
        val register = returnMatch.getInstruction<OneRegisterInstruction>().registerA

        PlayerButtonsLayoutLoadFingerprint.method.addInstruction(
            returnMatch.index,
            "invoke-static { v$register }, $EXTENSION_CLASS->relocateSleepTimer(Ljava/lang/Object;)V"
        )

        // Mark this patch active immediately when Morphe Settings initializes (even before playing a video).
        YouTubePreferenceFragmentInitializeFingerprint.method.addInstruction(
            0,
            "invoke-static {}, $CUSTOM_SETTINGS_EXTENSION_CLASS->markSleepTimerPatchIncluded()V"
        )
    }
}
