package io.github.ccch1mneyyy.dsh_app.phone.background

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager

/**
 * Inert window used only on DSH-Go's temporary screen-off focus display.
 * It is not a lock-screen overlay and must never be launched on the physical display.
 */
class ScreenOffFocusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (display?.name != "dsh-screen-off-focus") {
            finishAndRemoveTask()
            return
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_SECURE
        )
    }
}
