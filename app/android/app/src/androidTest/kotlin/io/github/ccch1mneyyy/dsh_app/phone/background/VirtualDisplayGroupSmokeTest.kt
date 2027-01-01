package io.github.ccch1mneyyy.dsh_app.phone.background

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Build
import android.view.Display
import android.test.InstrumentationTestCase

/**
 * Cloud-emulator smoke test for the platform primitives used by the background-display port.
 *
 * Runs as an instrumentation test but temporarily adopts the Android shell permission identity,
 * matching the privilege boundary used by DSH-Go's app_process helper. It does not turn the
 * physical screen off, unlock Keyguard, or interact with user data.
 */
class VirtualDisplayGroupSmokeTest : InstrumentationTestCase() {
    fun testTrustedOwnDisplayGroupCanBeCreatedAndReleased() {
        if (Build.VERSION.SDK_INT < 33) return

        val automation = instrumentation.uiAutomation
        var reader: ImageReader? = null
        var virtualDisplay: android.hardware.display.VirtualDisplay? = null
        automation.adoptShellPermissionIdentity()
        try {
            val context = instrumentation.targetContext
            val displayManager = context.getSystemService(DisplayManager::class.java)
            val names = listOf(
                "PUBLIC", "OWN_CONTENT_ONLY", "SUPPORTS_TOUCH", "TRUSTED",
                "OWN_FOCUS", "STEAL_TOP_FOCUS_DISABLED", "OWN_DISPLAY_GROUP", "ALWAYS_UNLOCKED"
            )
            val flags = names.fold(0) { acc, name ->
                val field = DisplayManager::class.java.getDeclaredField("VIRTUAL_DISPLAY_FLAG_$name")
                field.isAccessible = true
                acc or field.getInt(null)
            }
            reader = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 2)
            virtualDisplay = displayManager.createVirtualDisplay(
                "dsh-cloud-smoke",
                480,
                800,
                320,
                reader.surface,
                flags
            )

            assertNotNull("createVirtualDisplay returned null", virtualDisplay)
            val display = virtualDisplay!!.display
            assertTrue("Virtual display must not be the physical default display", display.displayId > Display.DEFAULT_DISPLAY)
            assertTrue("Virtual display must be valid", display.isValid)
            assertNotNull("DisplayManager must resolve the new display ID", displayManager.getDisplay(display.displayId))

            // Record platform support without requiring the test to wake any display group.
            val powerStub = Class.forName("android.os.IPowerManager")
            val perDisplayWake = powerStub.methods.any {
                it.name == "wakeUpWithDisplayId" && it.parameterTypes.size == 5
            }
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putInt("virtual_display_id", display.displayId)
                putInt("android_api", Build.VERSION.SDK_INT)
                putBoolean("wake_up_with_display_id_available", perDisplayWake)
            })
        } finally {
            runCatching { virtualDisplay?.release() }
            runCatching { reader?.close() }
            automation.dropShellPermissionIdentity()
        }
    }
}
