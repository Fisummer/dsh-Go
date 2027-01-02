package io.github.ccch1mneyyy.dsh_app.phone.background

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.view.Display

/**
 * Physical default-display interactivity. Once a virtual display runs in its own display group,
 * [PowerManager.isInteractive] stays true while that virtual group is awake even when the
 * physical screen is dark, so callers must inspect [Display.DEFAULT_DISPLAY] directly.
 */
internal object MainDisplayState {
    fun isInteractiveState(state: Int): Boolean? = when (state) {
        Display.STATE_ON, Display.STATE_VR, Display.STATE_ON_SUSPEND -> true
        Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> false
        else -> null
    }

    fun isOn(context: Context): Boolean {
        val state = runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
                ?.state
        }.getOrNull()
        isInteractiveState(state ?: Display.STATE_UNKNOWN)?.let { return it }
        return runCatching {
            context.getSystemService(PowerManager::class.java)?.isInteractive
        }.getOrNull() ?: true
    }
}
