package app.vaibhav.patches.youtube.shortsspeed

import app.morphe.patcher.Fingerprint
import com.android.tools.smali.dexlib2.AccessFlags

internal object ShortsPlayerStateSetOpenFingerprint : Fingerprint(
    definingClass = "Lapp/morphe/extension/youtube/shared/ShortsPlayerState;",
    name = "setOpen",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "V",
    parameters = listOf("Z")
)
