package app.vaibhav.patches.youtube.sleeptimer

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.InstructionLocation.MatchAfterImmediately
import app.morphe.patcher.methodCall
import app.morphe.patcher.opcode
import app.morphe.patcher.resource.ResourceType
import app.morphe.patcher.resourceLiteral
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode

internal object PlayerButtonsLayoutLoadFingerprint : Fingerprint(
    definingClass = "Lapp/morphe/extension/youtube/videoplayer/PlayerButtonsLayout;",
    name = "load",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "Lapp/morphe/extension/youtube/videoplayer/PlayerButtonsLayout;",
    parameters = emptyList(),
    filters = listOf(
        methodCall(
            definingClass = "Lapp/morphe/extension/youtube/videoplayer/PlayerButtonsLayout;",
            name = "parse"
        ),
        opcode(Opcode.MOVE_RESULT_OBJECT, MatchAfterImmediately()),
        opcode(Opcode.RETURN_OBJECT, MatchAfterImmediately())
    )
)

internal object SleepTimerInitializeTopButtonFingerprint : Fingerprint(
    definingClass = "Lapp/morphe/extension/youtube/videoplayer/SleepTimerButton;",
    name = "initializeTopButton",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "V",
    parameters = listOf("Landroid/view/View;")
)

/**
 * Matches the method that inflates YouTube's {@code controls_layout_stub} top player controls.
 * Mirrors original Morphe {@code PlayerTopControlsInflateFingerprint}.
 */
internal object PlayerTopControlsInflateFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
    returnType = "V",
    parameters = emptyList(),
    filters = listOf(
        resourceLiteral(ResourceType.ID, "controls_layout_stub"),
        methodCall(smali = "Landroid/view/ViewStub;->inflate()Landroid/view/View;"),
        opcode(Opcode.MOVE_RESULT_OBJECT, MatchAfterImmediately())
    )
)

/**
 * Matches the class that shows the player settings menu and holds the server menus for the video.
 * Mirrors original Morphe {@code PlayerSettingsMenuShowFingerprint}.
 */
internal object PlayerSettingsMenuShowFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
    returnType = "V",
    parameters = listOf("Landroid/view/View;", "I", "Ljava/util/Set;")
)

/**
 * Matches the menu merge helper whose return type identifies the menu fields on the class.
 * Mirrors original Morphe {@code PlayerSettingsMenuMergeFingerprint}.
 */
internal object PlayerSettingsMenuMergeFingerprint : Fingerprint(
    classFingerprint = PlayerSettingsMenuShowFingerprint,
    accessFlags = listOf(AccessFlags.STATIC),
    returnType = "L",
    parameters = listOf("L", "L")
)

/**
 * Matches {@code PlayerOverlayButton.initializeButton(View)} so we can attach the sleep timer
 * button directly beside the quality (FHD) icon even when {@code PlayerTopButtons.takeBottomButtons}
 * misses it (e.g. layout hierarchy or initialization-order changes on newer YouTube versions).
 */
internal object PlayerOverlayButtonInitializeFingerprint : Fingerprint(
    definingClass = "Lapp/morphe/extension/youtube/videoplayer/PlayerOverlayButton;",
    name = "initializeButton",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
    filters = listOf(
        opcode(Opcode.RETURN_VOID)
    )
)

/**
 * Matches the constructor of the player settings menu host class.
 * Mirrors original Morphe {@code PlayerSettingsMenuConstructorFingerprint}.
 */
internal object PlayerSettingsMenuConstructorFingerprint : Fingerprint(
    classFingerprint = PlayerSettingsMenuShowFingerprint,
    name = "<init>",
    filters = listOf(
        methodCall(smali = "Ljava/lang/Object;-><init>()V")
    )
)
