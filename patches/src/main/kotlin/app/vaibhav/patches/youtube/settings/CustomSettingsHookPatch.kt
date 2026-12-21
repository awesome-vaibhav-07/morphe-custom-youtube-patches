package app.vaibhav.patches.youtube.settings

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

internal const val CUSTOM_SETTINGS_EXTENSION_CLASS =
    "Lapp/vaibhav/extension/youtube/CustomSettingsExtension;"

internal object YouTubePreferenceFragmentInitializeFingerprint : Fingerprint(
    definingClass = "Lapp/morphe/extension/youtube/settings/preference/YouTubePreferenceFragment;",
    name = "initialize",
    returnType = "V",
    parameters = emptyList()
)

/**
 * Shared internal patch that injects the "Custom YouTube Patches" category into Morphe Settings.
 * Unnamed so it never appears as a separate patch in patches-list.json.
 */
internal val customSettingsHookPatch = patch(
    description = "Hooks Morphe Settings initialization to show toggles for custom patches."
) {
    extendWith("extensions/extension.mpe")

    execute {
        val method = YouTubePreferenceFragmentInitializeFingerprint.method
        val instructions = method.implementation?.instructions?.toList()
            ?: error("YouTubePreferenceFragment.initialize() has no instructions")

        // Prefer injecting right after initializeMainScreen(PreferenceScreen) so preferences are
        // available even when a nested screen is opened directly; fall back to the last return-void.
        val initializeMainIdx = instructions.indexOfFirst { insn ->
            insn.opcode == Opcode.INVOKE_VIRTUAL &&
                (insn as? ReferenceInstruction)?.reference?.let {
                    it is MethodReference && it.name == "initializeMainScreen"
                } == true
        }

        val targetIndex = if (initializeMainIdx >= 0) {
            initializeMainIdx + 1
        } else {
            val lastReturn = instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
            require(lastReturn >= 0) { "No return-void found in YouTubePreferenceFragment.initialize()" }
            lastReturn
        }

        method.addInstruction(
            targetIndex,
            "invoke-static { p0 }, $CUSTOM_SETTINGS_EXTENSION_CLASS->injectPreferences(Ljava/lang/Object;)V"
        )
    }
}
