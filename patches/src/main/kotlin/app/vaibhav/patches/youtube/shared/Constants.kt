package app.vaibhav.patches.youtube.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    val COMPATIBILITY_YOUTUBE = Compatibility(
        name = "YouTube",
        packageName = "com.google.android.youtube",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF0033,
        // No signature pin so the patches can be applied to both stock and already-Morphe-patched APKs.
        targets = listOf(
            AppTarget(
                version = "21.35.448"
            ),
            AppTarget(
                version = null,
                isExperimental = true
            )
        )
    )
}
