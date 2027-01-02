package io.github.ccch1mneyyy.dsh_app.phone.background

import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Inert blank window hosted ONLY on [ScreenOffFocus.DISPLAY_NAME] while the physical screen is off.
 *
 * Why this exists: task virtual displays carry `VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED` so
 * background tasks never steal input focus from the user's main screen. When the physical screen
 * turns off on Android 14+, the main display loses top focus and task virtual displays refuse top
 * focus, leaving WindowManager's global top focus null — which causes AOSP `AccessibilityController`
 * to skip window updates across ALL displays and freeze `UiAutomation.getWindowsOnAllDisplays()`.
 * A tiny temporary focus-capable virtual display holding this untouchable activity keeps a valid
 * top-focused window while the physical screen is dark, and tears down as soon as it lights up.
 */
class ScreenOffFocusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val currentDisplay = if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        if (Build.VERSION.SDK_INT < 34 || savedInstanceState != null ||
            currentDisplay == null || currentDisplay.displayId <= Display.DEFAULT_DISPLAY ||
            currentDisplay.name != ScreenOffFocus.DISPLAY_NAME
        ) {
            finishAndRemoveTask()
            return
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_SECURE,
        )
        window.setWindowAnimations(0)
    }
}

/** Bounds focus-display creation to at most 1 retry per screen-off cycle so failing ROMs never loop. */
internal class FocusAttempts(private val maxFailures: Int = 2) {
    private var failures = 0

    val canAttempt: Boolean get() = failures < maxFailures

    fun recordSuccess() {
        failures = 0
    }

    fun recordFailure() {
        if (failures < maxFailures) failures++
    }

    fun reset() {
        failures = 0
    }
}

internal class ScreenOffFocus(
    private val supported: Boolean = Build.VERSION.SDK_INT >= 34,
    private val mainOn: () -> Boolean,
    private val openFocusDisplay: () -> Int?,
    private val closeFocusDisplay: (Int) -> Unit,
    private val schedule: ((() -> Unit) -> AutoCloseable)? = null,
) {
    private val lock = Any()
    private val active = LinkedHashSet<Int>()
    private val attempts = FocusAttempts()
    private var focusDisplayId: Int? = null
    private var poller: AutoCloseable? = null

    private val executor by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "dsh-screen-off-focus").apply { isDaemon = true }
        }
    }

    val currentFocusDisplayId: Int?
        get() = synchronized(lock) { focusDisplayId }

    fun add(displayId: Int) {
        if (!supported || displayId <= Display.DEFAULT_DISPLAY) return
        val startPoll = synchronized(lock) {
            if (displayId == focusDisplayId) return
            val wasEmpty = active.isEmpty()
            active.add(displayId)
            wasEmpty && poller == null
        }
        if (startPoll) startPolling()
        sync()
    }

    fun remove(displayId: Int) {
        if (!supported) return
        var stopPoll: AutoCloseable? = null
        var releaseId: Int? = null
        synchronized(lock) {
            active.remove(displayId)
            if (active.isEmpty()) {
                stopPoll = poller
                poller = null
                releaseId = focusDisplayId
                focusDisplayId = null
                attempts.reset()
            }
        }
        runCatching { stopPoll?.close() }
        releaseId?.let { runCatching { closeFocusDisplay(it) } }
    }

    fun clear() {
        if (!supported) return
        val stopPoll: AutoCloseable?
        val releaseId: Int?
        synchronized(lock) {
            active.clear()
            stopPoll = poller
            poller = null
            releaseId = focusDisplayId
            focusDisplayId = null
            attempts.reset()
        }
        runCatching { stopPoll?.close() }
        releaseId?.let { runCatching { closeFocusDisplay(it) } }
    }

    /**
     * Polls rather than relying on `DisplayListener`: on Android 14+ display callbacks to `shell`
     * UID (2000) can be deferred as cached-process broadcasts while the physical screen is off.
     */
    fun sync() {
        if (!supported) return
        val screenOn = runCatching { mainOn() }.getOrDefault(true)
        var toClose: Int? = null
        var shouldOpen = false
        synchronized(lock) {
            if (active.isEmpty() || screenOn) {
                if (screenOn) attempts.reset()
                toClose = focusDisplayId
                focusDisplayId = null
            } else if (focusDisplayId == null && attempts.canAttempt) {
                shouldOpen = true
            }
        }
        if (toClose != null) {
            runCatching { closeFocusDisplay(toClose!!) }
            return
        }
        if (!shouldOpen) return
        val created = runCatching { openFocusDisplay() }.getOrNull()
        var discard: Int? = null
        synchronized(lock) {
            if (created == null) {
                attempts.recordFailure()
            } else if (active.isEmpty() || focusDisplayId != null || runCatching { mainOn() }.getOrDefault(true)) {
                discard = created
            } else {
                focusDisplayId = created
                attempts.recordSuccess()
            }
        }
        discard?.let { runCatching { closeFocusDisplay(it) } }
    }

    private fun startPolling() {
        val custom = schedule
        val handle = if (custom != null) {
            custom(::sync)
        } else {
            val future: ScheduledFuture<*> = executor.scheduleWithFixedDelay(
                { runCatching { sync() } },
                POLL_MS,
                POLL_MS,
                TimeUnit.MILLISECONDS,
            )
            AutoCloseable { future.cancel(false) }
        }
        val orphan = synchronized(lock) {
            if (active.isEmpty() || poller != null) handle else {
                poller = handle
                null
            }
        }
        runCatching { orphan?.close() }
    }

    companion object {
        const val DISPLAY_NAME = "dsh-screen-off-focus"
        const val POLL_MS = 300L
        private const val FOCUS_WIDTH = 120
        private const val FOCUS_HEIGHT = 160
        private const val FOCUS_DPI = 160
        // ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED on API 34+
        private const val BAL_ALLOWED = 1

        internal class PlatformHolder(
            private val privileged: Context,
            private val awake: DisplayAwake,
            private val topPackage: (Int) -> String?,
            private val prepareDisplay: (Int, Int) -> Unit,
            private val appPackage: String = Proto.APP_PACKAGE,
        ) {
            private val holderLock = Any()
            private var vd: VirtualDisplay? = null
            private var reader: ImageReader? = null

            fun open(): Int? = synchronized(holderLock) {
                closeLocked()
                val dm = privileged.getSystemService(DisplayManager::class.java) ?: return null
                val flags = BackgroundDisplayPurpose.SCREEN_OFF_FOCUS.flags()
                val ir = ImageReader.newInstance(FOCUS_WIDTH, FOCUS_HEIGHT, PixelFormat.RGBA_8888, 1)
                val created = try {
                    dm.createVirtualDisplay(DISPLAY_NAME, FOCUS_WIDTH, FOCUS_HEIGHT, FOCUS_DPI, ir.surface, flags)
                } catch (_: Throwable) {
                    runCatching { ir.close() }
                    return null
                }
                if (created == null || !created.display.isValid || created.display.displayId <= Display.DEFAULT_DISPLAY) {
                    runCatching { created?.release() }
                    runCatching { ir.close() }
                    return null
                }
                vd = created
                reader = ir
                val id = created.display.displayId
                prepareDisplay(id, flags)
                awake.beforeUse(id)
                if (!launchFocusActivity(created.display)) {
                    awake.remove(id)
                    closeLocked()
                    return null
                }
                id
            }

            fun close(displayId: Int) = synchronized(holderLock) {
                awake.remove(displayId)
                closeLocked()
            }

            private fun closeLocked() {
                val oldVd = vd
                val oldReader = reader
                vd = null
                reader = null
                runCatching { oldVd?.release() }
                runCatching { oldReader?.close() }
            }

            private fun startActivityAsShell(intent: Intent, options: Bundle): Boolean = runCatching {
                val manager = Class.forName("android.app.ActivityTaskManager")
                    .getMethod("getService").invoke(null)
                val method = manager.javaClass.methods.firstOrNull {
                    it.name == "startActivityAsUser" && it.parameterTypes.size in 11..12
                } ?: return@runCatching false
                val head = if (method.parameterTypes.size == 12) {
                    arrayOf<Any?>(null, PrivilegedShellContext.SHELL_PACKAGE, null)
                } else {
                    arrayOf<Any?>(null, PrivilegedShellContext.SHELL_PACKAGE)
                }
                // API 11+: caller, callingPackage, callingFeatureId, intent, resolvedType,
                // resultTo, resultWho, requestCode, flags, profilerInfo, options, userId.
                val args = arrayOf(
                    *head, intent, null, null, null, 0, 0, null, options, -2,
                )
                (method.invoke(manager, *args) as? Int)?.let { it >= 0 } ?: false
            }.getOrDefault(false)

            private fun launchFocusActivity(targetDisplay: Display): Boolean {
                val id = targetDisplay.displayId
                val intent = Intent().apply {
                    component = ComponentName(appPackage, ScreenOffFocusActivity::class.java.name)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION,
                    )
                }
                val options = ActivityOptions.makeBasic().apply {
                    launchDisplayId = id
                    runCatching {
                        ActivityOptions::class.java
                            .getMethod("setPendingIntentBackgroundActivityStartMode", Int::class.javaPrimitiveType)
                            .invoke(this, BAL_ALLOWED)
                    }
                }
                val optionsBundle = options.toBundle()
                // Mika starts the focus anchor through IActivityTaskManager as the real shell
                // caller. PendingIntent/context launch is only a fallback for non-shell test
                // contexts; it is not equivalent to shell UID execution.
                val sent = if (Process.myUid() == PrivilegedShellContext.SHELL_UID) {
                    startActivityAsShell(intent, optionsBundle)
                } else {
                    val displayContext = privileged.createDisplayContext(targetDisplay)
                    var pending: PendingIntent? = null
                    try {
                        pending = PendingIntent.getActivity(
                            displayContext,
                            id,
                            intent,
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        pending.send(privileged, 0, null, null, null, null, optionsBundle)
                        true
                    } catch (_: Throwable) {
                        runCatching {
                            displayContext.startActivity(intent, optionsBundle)
                            true
                        }.getOrDefault(false)
                    } finally {
                        pending?.let { runCatching { it.cancel() } }
                    }
                }
                if (!sent) return false
                val deadline = SystemClock.uptimeMillis() + 1_500L
                while (SystemClock.uptimeMillis() < deadline) {
                    if (topPackage(id) == appPackage) return true
                    try {
                        Thread.sleep(50L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                return false
            }
        }
    }
}
