package io.github.ccch1mneyyy.dsh_app.phone.background

/** Task content should survive unexpected display removal. Maintenance activities are disposable. */
internal enum class BackgroundDisplayPurpose {
    TASK, INPUT_PROBE, TARGET_SELF_CHECK;

    fun flags(resolve: (String) -> Int, sdkInt: Int = android.os.Build.VERSION.SDK_INT): Int {
        val commonNames = mutableListOf("PUBLIC", "OWN_CONTENT_ONLY", "SUPPORTS_TOUCH", "TRUSTED", "OWN_FOCUS",
            "STEAL_TOP_FOCUS_DISABLED")
        // Independent display-group power/keyguard policy is available from API 33.
        if (sdkInt >= 33 && this == TASK) commonNames += listOf("OWN_DISPLAY_GROUP", "ALWAYS_UNLOCKED")
        val common = commonNames.fold(0) { bits, name -> bits or resolve(name) }
        if (this == TASK) return common
        val maintenance = common or resolve("DESTROY_CONTENT_ON_REMOVAL")
        return if (this == INPUT_PROBE) maintenance or resolve("PRESENTATION") else maintenance
    }
}
