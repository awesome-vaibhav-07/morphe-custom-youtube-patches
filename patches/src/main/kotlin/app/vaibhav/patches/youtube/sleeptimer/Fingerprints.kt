package app.vaibhav.patches.youtube.sleeptimer

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.InstructionLocation.MatchAfterImmediately
import app.morphe.patcher.methodCall
import app.morphe.patcher.opcode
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
