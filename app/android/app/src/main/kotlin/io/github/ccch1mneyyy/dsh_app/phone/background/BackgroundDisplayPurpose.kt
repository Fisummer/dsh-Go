package io.github.ccch1mneyyy.dsh_app.phone.background

import android.os.Build

/** Task content should survive unexpected display removal. Maintenance activities are disposable. */
internal enum class BackgroundDisplayPurpose {
    TASK, INPUT_PROBE, TARGET_SELF_CHECK, SCREEN_OFF_FOCUS;

    /**
     * Stable framework bit values for VIRTUAL_DISPLAY_FLAG_*.
     * Several flags are hidden from the public SDK, so reflecting DisplayManager fields fails on AOSP.
     */
    fun flags(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        var flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or FLAG_ROTATES_WITH_CONTENT
        if (sdkInt >= 33) {
            flags = flags or FLAG_TOUCH_FEEDBACK_DISABLED or FLAG_TRUSTED or
                FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED
        }
        if (sdkInt >= 34) {
            flags = flags or FLAG_OWN_FOCUS
            if (this != SCREEN_OFF_FOCUS) flags = flags or FLAG_STEAL_TOP_FOCUS_DISABLED
        }
        return when (this) {
            TASK, SCREEN_OFF_FOCUS -> flags
            TARGET_SELF_CHECK -> flags or FLAG_DESTROY_CONTENT_ON_REMOVAL
            INPUT_PROBE -> flags or FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_PRESENTATION
        }
    }

    companion object {
        private const val FLAG_PUBLIC = 1 shl 0
        private const val FLAG_PRESENTATION = 1 shl 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14
        private const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16
    }
}
