package io.github.ccch1mneyyy.dsh_app.vde2e

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ccch1mneyyy.dsh_app.phone.background.BackgroundDisplayPurpose
import io.github.ccch1mneyyy.dsh_app.phone.background.DisplayAwake
import io.github.ccch1mneyyy.dsh_app.phone.background.DisplayWake
import io.github.ccch1mneyyy.dsh_app.phone.background.ScreenOffFocus
import io.github.ccch1mneyyy.dsh_app.phone.background.MainDisplayState
import io.github.ccch1mneyyy.dsh_app.phone.background.VirtualDisplayPowerRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ScreenOffVirtualDisplayE2ETest {

    @Test
    fun purposeFlagsIsolateDisplayGroupAndPerDisplayPowerApisWork() {
        if (Build.VERSION.SDK_INT < 34) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        uiAutomation.adoptShellPermissionIdentity()
        runCatching { runShell(uiAutomation, "settings put global hidden_api_policy 1") }

        var reader: ImageReader? = null
        var vd: VirtualDisplay? = null
        try {
            val context = instrumentation.targetContext
            val dm = context.getSystemService(DisplayManager::class.java)
            val flags = BackgroundDisplayPurpose.TASK.flags()
            val ownGroupFlag = 1 shl 11 // VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP

            reader = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 2)
            vd = dm.createVirtualDisplay("dsh-e2e-group", 480, 800, 320, reader.surface, flags)
            assertNotNull("VirtualDisplay creation returned null", vd)
            val displayId = vd!!.display.displayId
            assertTrue("Expected secondary displayId > 0", displayId > Display.DEFAULT_DISPLAY)

            val groupId = DisplayAwake.queryDisplayGroupId(displayId)
            // Mika intentionally treats an unreadable hidden displayGroupId as unknown-but-possibly-isolated
            // when OWN_DISPLAY_GROUP was requested. Only an explicit group ID of 0 disables keep-alive.
            assertTrue(
                "DisplayAwake.needed must preserve Mika's null-group fallback",
                DisplayAwake.needed(flags, ownGroupFlag, groupId),
            )
            if (groupId != null) {
                assertNotEquals("OWN_DISPLAY_GROUP must not share DEFAULT_DISPLAY_GROUP (0)", 0, groupId)
            }

            val powerService = DisplayWake.powerService()
            assertNotNull("IPowerManager binder must resolve", powerService)
            DisplayAwake.pokePowerUserActivity(powerService, displayId, SystemClock.uptimeMillis())

            val wake = DisplayWake.fromServiceManager("com.android.shell")
            assertNotNull(wake)
            // Mika treats wakeUpWithDisplayId as an optional platform capability:
            // detect the actual Binder method signature, not an SDK-level assumption.
            // API 36 vendor/AOSP builds may differ; unavailable means this capability is absent.
            val binderHasPerDisplayWake = powerService!!.javaClass.methods.any {
                it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(
                    arrayOf(
                        Long::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        String::class.java,
                        String::class.java,
                        Int::class.javaPrimitiveType,
                    ),
                )
            }
            assertEquals("DisplayWake availability must match the actual Binder signature",
                binderHasPerDisplayWake, wake!!.available)
        } finally {
            runCatching { vd?.release() }
            runCatching { reader?.close() }
            runCatching { instrumentation.uiAutomation.dropShellPermissionIdentity() }
        }
    }

    @Test
    fun virtualDisplayAppRendersUpdatesTreeAndAcceptsTouchAndTargetedKeysWhileScreenOffAndPinLocked() {
        if (Build.VERSION.SDK_INT < 34) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        uiAutomation.adoptShellPermissionIdentity()
        runCatching { runShell(uiAutomation, "settings put global hidden_api_policy 1") }
        uiAutomation.serviceInfo?.let { info ->
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            uiAutomation.serviceInfo = info
        }

        val context = instrumentation.targetContext
        val dm = context.getSystemService(DisplayManager::class.java)
        val km = context.getSystemService(KeyguardManager::class.java)
        val inputManager = context.getSystemService(InputManager::class.java)
        val powerRig = VirtualDisplayPowerRig(context)
        val frames = AtomicInteger(0)
        val mainHandler = Handler(Looper.getMainLooper())

        var reader: ImageReader? = null
        var vd: VirtualDisplay? = null
        var pinConfigured = false
        var screenTurnedOff = false
        var focusProbePid: Int? = null
        var focusProbeLogFile: String? = null
        var focusProbeStopFile: String? = null

        try {
            ScreenOffTargetActivity.resetState()

            // 1. Configure PIN lock and put the physical default display to sleep.
            val pinOut = runShell(uiAutomation, "locksettings set-pin 1234")
            pinConfigured = !pinOut.contains("Error", ignoreCase = true)
            runShell(uiAutomation, "settings put secure lock_screen_lock_after_timeout 0")

            // Launch the real UID-2000 process before turning the physical screen off.
            // UiAutomation.executeShellCommand can stop returning output after screen-off on
            // emulator images, so the process waits internally for the screen-off transition.
            focusProbeStopFile = "/data/local/tmp/dsh-focus-stop-${SystemClock.uptimeMillis()}"
            focusProbeLogFile = "/data/local/tmp/dsh-focus-log-${SystemClock.uptimeMillis()}"
            focusProbePid = startShellFocusProbe(
                uiAutomation,
                context.applicationInfo.sourceDir,
                focusProbeStopFile!!,
                focusProbeLogFile!!,
                45_000L,
            )

            runShell(uiAutomation, "input keyevent 223") // KEYCODE_SLEEP

            assertTrue(
                "Physical DEFAULT_DISPLAY did not turn off",
                waitUntil(8_000L) { !MainDisplayState.isOn(context) },
            )
            screenTurnedOff = true

            if (pinConfigured) {
                assertTrue(
                    "Keyguard did not enter locked state after PIN + sleep",
                    waitUntil(6_000L) { km.isKeyguardLocked },
                )
            }

            // 2. While screen-off & locked, create TASK VirtualDisplay and register with VirtualDisplayPowerRig.
            val flags = BackgroundDisplayPurpose.TASK.flags()
            reader = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 3).also { ir ->
                ir.setOnImageAvailableListener({ src ->
                    src.acquireLatestImage()?.use { frames.incrementAndGet() }
                }, mainHandler)
            }
            vd = dm.createVirtualDisplay("dsh-e2e-task", 480, 800, 320, reader.surface, flags)
            assertNotNull("createVirtualDisplay failed while screen-off", vd)
            val displayId = vd!!.display.displayId
            assertTrue(displayId > Display.DEFAULT_DISPLAY)

            // The instrumentation process remains app UID after adoptShellPermissionIdentity().
            // The real UID-2000 probe was started before sleep and now observes screen-off itself.
            powerRig.onDisplayCreated(displayId, flags, trackScreenOffFocus = false)
            val focusMounted = waitUntil(8_000L) {
                dm.displays.any { it.name == ScreenOffFocus.DISPLAY_NAME }
            }
            if (!focusMounted) {
                // Wake first, then retrieve the shell process log; do not issue shell commands
                // while the physical display is off.
                runCatching { runShell(uiAutomation, "input keyevent 224") }
                screenTurnedOff = false
                val probeLog = runCatching {
                    runShell(uiAutomation, "cat '$focusProbeLogFile' 2>/dev/null")
                }.getOrDefault("<probe log unavailable>")
                throw AssertionError(
                    "Shell ScreenOffFocus did not mount. pid=$focusProbePid log=$probeLog",
                )
            }

            // 3. Launch target Activity onto the virtual display while phone is screen-off & PIN-locked.
            powerRig.beforeUse(displayId)
            val launchIntent = Intent(context, ScreenOffTargetActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
            val options = ActivityOptions.makeBasic().apply { launchDisplayId = displayId }.toBundle()
            context.createDisplayContext(vd.display).startActivity(launchIntent, options)

            assertTrue(
                "Target Activity did not reach RESUMED on virtual display while locked (ALWAYS_UNLOCKED check)",
                waitUntil(6_000L) { ScreenOffTargetActivity.resumed.get() },
            )
            assertTrue(
                "VirtualDisplay did not render initial frames while physical screen is off",
                waitUntil(6_000L) { frames.get() > 0 },
            )

            // 4. Verify UiAutomation.getWindowsOnAllDisplays() sees live tree on virtual display while screen-off.
            assertTrue(
                "UiAutomation tree on virtual display missing initial Count:0 Key:0 while screen-off",
                waitUntil(6_000L) { displayTreeContains(uiAutomation, displayId, "Count:0 Key:0") },
            )

            // 5. Inject touch tap on virtual display via VirtualDisplayPowerRig.injectInput while screen-off & locked.
            val framesBeforeTap = frames.get()
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 240f, 400f, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                assertTrue(
                    "Touch ACTION_DOWN rejected on virtual display while screen-off",
                    powerRig.injectInput(inputManager, down, displayId, 2),
                )
            } finally {
                down.recycle()
            }
            SystemClock.sleep(50L)
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 240f, 400f, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                assertTrue(
                    "Touch ACTION_UP rejected on virtual display while screen-off",
                    powerRig.injectInput(inputManager, up, displayId, 2),
                )
            } finally {
                up.recycle()
            }

            assertTrue(
                "Target Activity did not receive touch click while screen-off & locked",
                waitUntil(5_000L) { ScreenOffTargetActivity.clickCount.get() == 1 },
            )
            assertTrue(
                "VirtualDisplay did not render post-tap frame while screen-off",
                waitUntil(5_000L) { frames.get() > framesBeforeTap },
            )
            assertTrue(
                "UiAutomation tree did not dynamically update to Count:1 while screen-off",
                waitUntil(5_000L) { displayTreeContains(uiAutomation, displayId, "Count:1 Key:0") },
            )

            // 6. Inject UID-targeted KEYCODE_ENTER via VirtualDisplayPowerRig.injectInput while screen-off.
            val appUid = context.applicationInfo.uid
            val keyTime = SystemClock.uptimeMillis()
            val keyDown = KeyEvent(
                keyTime, keyTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
            )
            assertTrue(
                "Targeted KEYCODE_ENTER DOWN rejected while screen-off",
                powerRig.injectInput(inputManager, keyDown, displayId, 2, targetUid = appUid),
            )
            SystemClock.sleep(20L)
            val keyUp = KeyEvent(
                keyTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
            )
            assertTrue(
                "Targeted KEYCODE_ENTER UP rejected while screen-off",
                powerRig.injectInput(inputManager, keyUp, displayId, 2, targetUid = appUid),
            )

            assertTrue(
                "Target Activity did not receive targeted KEYCODE_ENTER while screen-off",
                waitUntil(5_000L) { ScreenOffTargetActivity.lastKeyCode.get() == KeyEvent.KEYCODE_ENTER },
            )
            assertTrue(
                "UiAutomation tree did not update after targeted key event while screen-off",
                waitUntil(5_000L) {
                    displayTreeContains(uiAutomation, displayId, "Count:1 Key:${KeyEvent.KEYCODE_ENTER}")
                },
            )

            // 7. Physical screen MUST still be OFF and locked (never woken by virtual display activity!).
            assertFalse("Physical main screen must remain OFF throughout virtual display work", MainDisplayState.isOn(context))
            if (pinConfigured) {
                assertTrue("Device keyguard must remain locked throughout virtual display work", km.isKeyguardLocked)
            }

            // 8. Wake physical screen and verify ScreenOffFocus tears down dsh-screen-off-focus automatically.
            runShell(uiAutomation, "input keyevent 224") // KEYCODE_WAKEUP
            screenTurnedOff = false
            assertTrue("Physical screen did not wake on KEYCODE_WAKEUP", waitUntil(6_000L) { MainDisplayState.isOn(context) })
            assertTrue(
                "Shell ScreenOffFocus must release its display once the physical screen turns back on",
                waitUntil(5_000L) { dm.displays.none { it.name == ScreenOffFocus.DISPLAY_NAME } },
            )

            instrumentation.sendStatus(0, Bundle().apply {
                putInt("sdk", Build.VERSION.SDK_INT)
                putInt("virtual_display_id", displayId)
                putBoolean("pin_configured", pinConfigured)
                putInt("rendered_frames", frames.get())
            })
        } finally {
            focusProbeStopFile?.let { path -> runCatching { runShell(uiAutomation, "touch '$path'") } }
            focusProbePid?.let { pid -> runCatching { runShell(uiAutomation, "kill $pid") } }
            focusProbeLogFile?.let { path -> runCatching { runShell(uiAutomation, "rm -f '$path'") } }
            runCatching { powerRig.shutdown() }
            runCatching { vd?.release() }
            runCatching { reader?.close() }
            if (screenTurnedOff) {
                runCatching { runShell(uiAutomation, "input keyevent 224") }
            }
            if (pinConfigured) {
                runCatching { runShell(uiAutomation, "locksettings clear --old 1234") }
            }
            runCatching { runShell(uiAutomation, "wm dismiss-keyguard") }
            runCatching { uiAutomation.dropShellPermissionIdentity() }
        }
    }

    private fun startShellFocusProbe(
        uiAutomation: UiAutomation,
        apkPath: String,
        stopFile: String,
        logFile: String,
        holdMs: Long,
    ): Int {
        assertTrue("Instrumentation target APK path is missing: $apkPath", apkPath.endsWith(".apk"))
        val className = "io.github.ccch1mneyyy.dsh_app.phone.background.ScreenOffFocusProbeMain"
        val preflight = runShell(
            uiAutomation,
            "id; ls -l '$apkPath'; command -v app_process; echo DSH_SHELL_PREFLIGHT_OK",
        )
        assertTrue("Shell preflight failed before screen-off: $preflight",
            preflight.contains("DSH_SHELL_PREFLIGHT_OK"))
        assertTrue("Shell preflight did not confirm uid 2000: $preflight",
            preflight.lineSequence().any { it.contains("uid=2000") })

        // executeShellCommand's shell expands $! and returns the child PID. The app_process
        // redirects all output to a file and waits internally for the physical screen-off event.
        val launch = "CLASSPATH='$apkPath' app_process /system/bin $className '$stopFile' $holdMs > '$logFile' 2>&1 < /dev/null & echo ${'$'}!"
        val launchOutput = runShell(uiAutomation, launch).trim()
        return launchOutput.lineSequence().lastOrNull()?.toIntOrNull()
            ?: throw AssertionError(
                "Unable to launch UID-2000 ScreenOffFocus app_process before screen-off. " +
                    "preflight=$preflight launchOutput=$launchOutput " +
                    "log=${runCatching { runShell(uiAutomation, "cat '$logFile' 2>/dev/null") }.getOrDefault("")}",
            )
    }

    private fun displayTreeContains(uiAutomation: UiAutomation, displayId: Int, needle: String): Boolean {
        val windows = uiAutomation.windowsOnAllDisplays.get(displayId) ?: return false
        for (window in windows) {
            val root = window.root ?: continue
            try {
                if (nodeTreeContains(root, needle)) return true
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }
        return false
    }

    private fun nodeTreeContains(node: AccessibilityNodeInfo, needle: String): Boolean {
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.contains(needle) || desc.contains(needle)) return true
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                if (nodeTreeContains(child, needle)) return true
            } finally {
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }
        return false
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (runCatching(predicate).getOrDefault(false)) return true
            SystemClock.sleep(100L)
        }
        return runCatching(predicate).getOrDefault(false)
    }

    private fun runShell(uiAutomation: UiAutomation, cmd: String): String {
        // executeShellCommand(String) delegates to Runtime.exec(String), which tokenizes on
        // whitespace and does NOT invoke a shell. Compound commands such as "id; ls" therefore
        // try to execute a binary literally named "id;". Start sh explicitly and feed its stdin.
        val pipes = uiAutomation.executeShellCommandRwe("sh")
        // AOSP contract is [stdout, stdin, stderr] (not [stdin, stdout, stderr]).
        val stdout = ParcelFileDescriptor.AutoCloseInputStream(pipes[0])
        val stdin = ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])
        val stderr = ParcelFileDescriptor.AutoCloseInputStream(pipes[2])
        stdin.use { input ->
            input.write((cmd + "\nexit\n").toByteArray(Charsets.UTF_8))
            input.flush()
        }
        val out = stdout.bufferedReader().use { it.readText() }
        val err = stderr.bufferedReader().use { it.readText() }
        return if (err.isBlank()) out else out + err
    }
}
