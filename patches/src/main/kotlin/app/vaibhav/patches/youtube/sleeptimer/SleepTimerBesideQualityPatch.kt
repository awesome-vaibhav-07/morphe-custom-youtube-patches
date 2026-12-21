package app.vaibhav.patches.youtube.sleeptimer

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val EXTENSION_CLASS =
    "Lapp/vaibhav/extension/youtube/SleepTimerBesideQualityExtension;"

@Suppress("unused")
val sleepTimerBesideQualityPatch = patch(
    name = "Sleep timer beside quality",
    description = "Relocates the sleep timer button from the top bar to immediately beside the quality (FHD) icon in the video player (universal versions).",
    default = false
) {
    extendWith("extensions/extension.mpe")

    execute {
        val returnMatch = PlayerButtonsLayoutLoadFingerprint.instructionMatches.last()
        val register = returnMatch.getInstruction<OneRegisterInstruction>().registerA

        PlayerButtonsLayoutLoadFingerprint.method.addInstruction(
            returnMatch.index,
            "invoke-static { v$register }, $EXTENSION_CLASS->relocateSleepTimer(Ljava/lang/Object;)V"
        )
    }
}
