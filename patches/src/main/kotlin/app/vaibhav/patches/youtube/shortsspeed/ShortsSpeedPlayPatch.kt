package app.vaibhav.patches.youtube.shortsspeed

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.vaibhav.patches.youtube.shared.Constants.COMPATIBILITY_YOUTUBE

private const val EXTENSION_CLASS =
    "Lapp/vaibhav/extension/youtube/ShortsSpeedPlayExtension;"

@Suppress("unused")
val shortsSpeedPlayPatch = patch(
    name = "Shorts speed play",
    description = "Adds Instagram Reels-style hold-to-speed-up playback on the left or right edge of the YouTube Shorts player.",
    default = true
) {
    compatibleWith(COMPATIBILITY_YOUTUBE)

    extendWith("extensions/extension.mpe")

    execute {
        ShortsPlayerStateSetOpenFingerprint.method.addInstruction(
            0,
            "invoke-static { p0 }, $EXTENSION_CLASS->onShortsStateChanged(Z)V"
        )
    }
}
