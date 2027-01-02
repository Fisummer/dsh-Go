package io.github.ccch1mneyyy.dsh_app.phone.background

/** Task content should survive unexpected display removal. Maintenance activities are disposable. */
internal enum class BackgroundDisplayPurpose {
    TASK, INPUT_PROBE, TARGET_SELF_CHECK, SCREEN_OFF_FOCUS;

    fun flags(resolve: (String) -> Int): Int {
        val base = listOf(
            "PUBLIC",
            "OWN_CONTENT_ONLY",
            "SUPPORTS_TOUCH",
            "TRUSTED",
            "OWN_DISPLAY_GROUP",
            "ALWAYS_UNLOCKED",
            "TOUCH_FEEDBACK_DISABLED",
            "OWN_FOCUS",
        ).fold(0) { bits, name -> bits or resolve(name) }
        // Only the transient screen-off focus display may hold global top focus while the physical
        // screen is dark; task and self-check virtual displays never steal main-screen focus.
        if (this == SCREEN_OFF_FOCUS) return base or resolve("DESTROY_CONTENT_ON_REMOVAL")
        val isolated = base or resolve("STEAL_TOP_FOCUS_DISABLED")
        if (this == TASK) return isolated
        val maintenance = isolated or resolve("DESTROY_CONTENT_ON_REMOVAL")
        return if (this == INPUT_PROBE) maintenance or resolve("PRESENTATION") else maintenance
    }
}
