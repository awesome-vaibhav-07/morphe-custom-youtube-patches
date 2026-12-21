package app.vaibhav.patches.youtube.sleeptimer

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.addPatchInterface
import app.vaibhav.patches.youtube.settings.CUSTOM_SETTINGS_EXTENSION_CLASS
import app.vaibhav.patches.youtube.settings.YouTubePreferenceFragmentInitializeFingerprint
import app.vaibhav.patches.youtube.settings.customSettingsHookPatch
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val EXTENSION_CLASS =
    "Lapp/vaibhav/extension/youtube/SleepTimerBesideQualityExtension;"
private const val MORPHE_SLEEP_TIMER_BUTTON =
    "Lapp/morphe/extension/youtube/videoplayer/SleepTimerButton;"
private const val MORPHE_PLAYER_SETTINGS_MENU_INTERFACE =
    $$"Lapp/morphe/extension/youtube/videoplayer/SleepTimerButton$PlayerSettingsMenu;"

private val SLEEP_TIMER_DRAWABLES = listOf(
    "morphe_sleep_timer_button_fluent.xml",
    "morphe_sleep_timer_button_ionicons.xml",
    "morphe_sleep_timer_button_phosphor.xml",
    "morphe_sleep_timer_button_phosphor_duotone.xml",
    "morphe_sleep_timer_button_phosphor_fill.xml",
    "morphe_sleep_timer_button_phosphor_light.xml",
    "morphe_sleep_timer_button_sharp.xml",
)

/**
 * Ensures all sleep timer icon style drawables from the original Morphe patch are present
 * in the target APK so {@code PlayerButton.SLEEP_TIMER.getIconId()} never throws.
 * Unnamed so it never appears as a separate patch in patches-list.json.
 */
internal val sleepTimerResourcesPatch = resourcePatch(
    description = "Copies missing sleep timer icon style drawables into the APK."
) {
    execute {
        for (name in SLEEP_TIMER_DRAWABLES) {
            val target = get("res/drawable/$name")
            if (target.exists() && target.length() > 0L) {
                continue
            }
            target.parentFile?.mkdirs()
            openBundledResource("sleeptimerbutton/drawable/$name")?.use { input ->
                Files.copy(input, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}

private fun openBundledResource(path: String): InputStream? {
    val loaders = listOfNotNull(
        SleepTimerBesideQualityExtensionHolder::class.java.classLoader,
        Thread.currentThread().contextClassLoader,
        ClassLoader.getSystemClassLoader(),
    )
    for (loader in loaders) {
        loader.getResourceAsStream(path)?.let { return it }
        loader.getResourceAsStream("/$path")?.let { return it }
    }
    return null
}

private object SleepTimerBesideQualityExtensionHolder

@Suppress("unused")
val sleepTimerBesideQualityPatch = patch(
    name = "Sleep timer beside quality",
    description = "Installs the full Morphe sleep timer button (hooks + icons + missing-icon fallback), adds Morphe Settings toggles, and relocates it beside the quality (FHD) icon (universal versions).",
    default = false
) {
    dependsOn(
        customSettingsHookPatch,
        sleepTimerResourcesPatch,
    )

    extendWith("extensions/extension.mpe")

    execute {
        // 1. Guard SleepTimerButton.initializeTopButton against missing icon resources on some devices/versions.
        SleepTimerInitializeTopButtonFingerprint.methodOrNull?.let { initMethod ->
            if (!callsMethod(initMethod, EXTENSION_CLASS, "ensureSleepTimerIconFallback")) {
                initMethod.addInstruction(
                    0,
                    "invoke-static { p0 }, $EXTENSION_CLASS->ensureSleepTimerIconFallback(Landroid/view/View;)V"
                )
            }
        }

        // 2. Ensure SleepTimerButton.initializeTopButton(view) is hooked into controls_layout_stub inflation.
        //    Skips cleanly if the original Morphe "Sleep timer button" patch already applied it.
        val topInflateFp = PlayerTopControlsInflateFingerprint
        val topInflateMethod = topInflateFp.methodOrNull
        if (topInflateMethod != null && !callsMethod(topInflateMethod, MORPHE_SLEEP_TIMER_BUTTON, "initializeTopButton")) {
            val inflatedView = topInflateFp.instructionMatches.lastOrNull()
            if (inflatedView != null) {
                val register = inflatedView.getInstruction<OneRegisterInstruction>().registerA
                topInflateMethod.addInstruction(
                    inflatedView.index + 1,
                    "invoke-static { v$register }, $MORPHE_SLEEP_TIMER_BUTTON->initializeTopButton(Landroid/view/View;)V"
                )
            }
        }

        // 3. Ensure PlayerSettingsMenu interface AND constructor hook are installed together.
        //    Never inject setPlayerSettingsMenu(p0) unless the class actually implements the interface,
        //    preventing VerifyError / ClassCastException on mismatched YouTube builds.
        val showClass = PlayerSettingsMenuShowFingerprint.classDefOrNull
        var interfaceReady = showClass?.interfaces?.contains(MORPHE_PLAYER_SETTINGS_MENU_INTERFACE) == true

        if (showClass != null && !interfaceReady && showClass.methods.none { it.name == "patch_getMenus" }) {
            val mergeMethod = PlayerSettingsMenuMergeFingerprint.methodOrNull
            val menuType = mergeMethod?.returnType
            if (menuType != null &&
                menuType.startsWith("L") &&
                menuType != "Ljava/lang/Object;" &&
                menuType != "Ljava/lang/String;"
            ) {
                val menuFields = showClass.fields.filter { it.type == menuType }
                if (menuFields.isNotEmpty()) {
                    showClass.addPatchInterface(
                        MORPHE_PLAYER_SETTINGS_MENU_INTERFACE,
                        "patch_getMenus",
                        """
                            const/16 v0, ${menuFields.size}
                            new-array v0, v0, [Lcom/google/protobuf/MessageLite;
                        """ + menuFields.withIndex().joinToString("") { (index, field) ->
                            """
                                const/16 v1, $index
                                iget-object v2, p0, $field
                                aput-object v2, v0, v1
                            """
                        } + """
                            return-object v0
                        """
                    )
                    interfaceReady = true
                }
            }
        }

        if (interfaceReady && showClass != null) {
            val ctorFp = PlayerSettingsMenuConstructorFingerprint
            val ctorMethod = ctorFp.methodOrNull
            val ctorClass = ctorFp.classDefOrNull
            val objInit = ctorFp.instructionMatches.firstOrNull()
            if (ctorMethod != null &&
                ctorClass?.type == showClass.type &&
                objInit != null &&
                !callsMethod(ctorMethod, MORPHE_SLEEP_TIMER_BUTTON, "setPlayerSettingsMenu")
            ) {
                ctorMethod.addInstruction(
                    objInit.index + 1,
                    "invoke-static { p0 }, $MORPHE_SLEEP_TIMER_BUTTON->" +
                        "setPlayerSettingsMenu($MORPHE_PLAYER_SETTINGS_MENU_INTERFACE)V"
                )
            }
        }

        // 4. Relocate SLEEP_TIMER immediately to the left of VIDEO_QUALITY (FHD) in the bottom overlay bar.
        val loadFp = PlayerButtonsLayoutLoadFingerprint
        val loadMethod = loadFp.methodOrNull
        val returnMatch = loadFp.instructionMatches.lastOrNull()
        if (loadMethod != null && returnMatch != null &&
            !callsMethod(loadMethod, EXTENSION_CLASS, "relocateSleepTimer")
        ) {
            val register = returnMatch.getInstruction<OneRegisterInstruction>().registerA
            loadMethod.addInstruction(
                returnMatch.index,
                "invoke-static { v$register }, $EXTENSION_CLASS->relocateSleepTimer(Ljava/lang/Object;)V"
            )
        }

        // 4b. Directly ensure SLEEP_TIMER is added beside VIDEO_QUALITY (FHD) inside
        //     PlayerOverlayButton.initializeButton(View) (before its first return-void, inside the try block).
        //     Prevents the button from vanishing if PlayerTopButtons.findControls() returns null,
        //     PlayerTopButtons.Row fails to inflate, or Lnzs.D() runs after Loaj.a().
        val overlayInitFp = PlayerOverlayButtonInitializeFingerprint
        val overlayInitMethod = overlayInitFp.methodOrNull
        val firstReturnVoid = overlayInitFp.instructionMatches.firstOrNull()
        if (overlayInitMethod != null && firstReturnVoid != null &&
            !callsMethod(overlayInitMethod, EXTENSION_CLASS, "initializeBottomButton")
        ) {
            overlayInitMethod.addInstruction(
                firstReturnVoid.index,
                "invoke-static { p0 }, $EXTENSION_CLASS->initializeBottomButton(Landroid/view/View;)V"
            )
        }

        // 5. Mark this patch active immediately when Morphe Settings initializes (even before playing a video).
        YouTubePreferenceFragmentInitializeFingerprint.method.addInstruction(
            0,
            "invoke-static {}, $CUSTOM_SETTINGS_EXTENSION_CLASS->markSleepTimerPatchIncluded()V"
        )
    }
}

private fun callsMethod(
    method: com.android.tools.smali.dexlib2.iface.Method,
    definingClass: String,
    name: String,
): Boolean {
    val instructions = method.implementation?.instructions ?: return false
    return instructions.any { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        ref != null && ref.definingClass == definingClass && ref.name == name
    }
}
