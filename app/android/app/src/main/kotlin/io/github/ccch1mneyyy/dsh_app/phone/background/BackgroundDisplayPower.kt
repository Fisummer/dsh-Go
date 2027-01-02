package io.github.ccch1mneyyy.dsh_app.phone.background

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import java.lang.reflect.Method
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import io.github.ccch1mneyyy.dsh_app.BuildConfig

/**
 * Owns the power/focus helpers for DSH-Go's privileged background display.
 *
 * The helper process must outlive the task display: Android destroys the display and its
 * Activity tasks when the process which owns the VirtualDisplay exits.
 */
internal class BackgroundDisplayPower(private val context: Context) {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val awake = BackgroundDisplayAwake(context)
    private val focus = ScreenOffFocusManager(context)

    fun displayCreated(display: Display) {
        awake.start(display)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            focus.add(display.displayId)
        }
    }

    fun beforeUse(display: Display) {
        awake.beforeUse(display.displayId)
    }

    fun displayReleased(displayId: Int) {
        focus.remove(displayId)
        awake.stop(displayId)
    }

    fun close() {
        focus.clear()
        awake.stopAll()
    }
}

/**
 * Keeps an OWN_DISPLAY_GROUP display interactive without keeping the physical display awake.
 *
 * userActivity(displayId, ...) only refreshes that display group's activity timeout. When the
 * main display is off, wakeUpWithDisplayId is used if the platform exposes it. There is
 * deliberately no global wakeUp fallback: that could light the user's physical screen.
 */
internal class BackgroundDisplayAwake(private val context: Context) {
    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dsh-display-awake").apply { isDaemon = true }
    }
    private val running = mutableMapOf<Int, ScheduledFuture<*>>()
    private val wokenAt = mutableMapOf<Int, Long>()

    private val powerService: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "power")
            Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.getOrNull()
    }

    private val userActivity: Method? by lazy {
        powerService?.javaClass?.methods?.firstOrNull {
            it.name == "userActivity" && it.parameterTypes.contentEquals(
                arrayOf(Int::class.javaPrimitiveType, Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            )
        }
    }

    private val wakeWithDisplay: Method? by lazy {
        powerService?.javaClass?.methods?.firstOrNull {
            it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(
                arrayOf(Long::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                    String::class.java, String::class.java, Int::class.javaPrimitiveType)
            )
        }
    }

    fun start(display: Display) {
        val id = display.displayId
        if (id <= Display.DEFAULT_DISPLAY) return
        val group = displayGroup(id)
        // If an OEM hides DisplayInfo.displayGroupId, successful API-33+ OWN_DISPLAY_GROUP
        // creation is the best available evidence that this is a private group.
        if (group == DEFAULT_GROUP || (group == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)) return
        synchronized(running) {
            if (running.containsKey(id)) return
            val future = scheduler.scheduleWithFixedDelay({
                if (!mainDisplayOn()) wakeGroup(id)
                if (!poke(id)) stop(id)
            }, 0, PERIOD_MS, TimeUnit.MILLISECONDS)
            running[id] = future
        }
    }

    /** Call before launching or injecting into a display; a sleeping display drops input. */
    fun beforeUse(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY || !isRunning(displayId) || mainDisplayOn()) return
        if (wakeGroup(displayId)) {
            val since = synchronized(wokenAt) { wokenAt[displayId] } ?: SystemClock.uptimeMillis()
            val remaining = since + SETTLE_MS - SystemClock.uptimeMillis()
            if (remaining > 0) runCatching { Thread.sleep(remaining) }
        }
    }

    fun stop(displayId: Int) {
        synchronized(running) { running.remove(displayId) }?.cancel(false)
        synchronized(wokenAt) { wokenAt.remove(displayId) }
    }

    fun stopAll() {
        val futures = synchronized(running) { running.values.toList().also { running.clear() } }
        futures.forEach { it.cancel(false) }
        synchronized(wokenAt) { wokenAt.clear() }
    }

    private fun isRunning(id: Int): Boolean = synchronized(running) { id in running }

    private fun poke(displayId: Int): Boolean = runCatching {
        val power = powerService ?: return false
        val method = userActivity ?: return false
        method.invoke(power, displayId, SystemClock.uptimeMillis(), EVENT_TOUCH, 0)
        true
    }.getOrDefault(false)

    private fun wakeGroup(displayId: Int): Boolean = runCatching {
        val power = powerService ?: return false
        val method = wakeWithDisplay ?: return false
        method.invoke(power, SystemClock.uptimeMillis(), WAKE_REASON_APPLICATION,
            "dsh:background-display", context.opPackageName, displayId)
        synchronized(wokenAt) { wokenAt.putIfAbsent(displayId, SystemClock.uptimeMillis()) }
        true
    }.getOrDefault(false)

    private fun mainDisplayOn(): Boolean {
        val state = runCatching { context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull()
        return when (state) {
            Display.STATE_ON, Display.STATE_VR, Display.STATE_ON_SUSPEND -> true
            Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> false
            else -> runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive == true }
                .getOrDefault(true)
        }
    }

    @SuppressLint("PrivateApi")
    private fun displayGroup(displayId: Int): Int? = runCatching {
        val global = Class.forName("android.hardware.display.DisplayManagerGlobal")
            .getMethod("getInstance").invoke(null)!!
        val info = global.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            .invoke(global, displayId)!!
        info.javaClass.getField("displayGroupId").getInt(info)
    }.getOrNull()

    companion object {
        private const val DEFAULT_GROUP = 0
        private const val PERIOD_MS = 4_000L
        private const val SETTLE_MS = 500L
        private const val EVENT_TOUCH = 2
        private const val WAKE_REASON_APPLICATION = 2
    }
}

/**
 * Android 14+ may stop refreshing Accessibility windows while the physical display is off and
 * all task displays intentionally avoid stealing top focus. A tiny shared auxiliary display
 * hosts an inert focus Activity until the main display wakes or the last task display is released.
 */
internal class ScreenOffFocusManager(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val active = mutableSetOf<Int>()
    private var focusDisplay: VirtualDisplay? = null
    private var focusReader: ImageReader? = null
    private var attempts = 2
    private var lastMainOn = mainDisplayOn()

    private val poll = object : Runnable {
        override fun run() {
            val on = mainDisplayOn()
            if (on != lastMainOn || (!on && focusDisplay == null && attempts > 0)) update()
            if (active.isNotEmpty()) handler.postDelayed(this, POLL_MS)
        }
    }

    fun add(displayId: Int) {
        handler.post {
            if (displayId <= Display.DEFAULT_DISPLAY) return@post
            active.add(displayId)
            update()
            handler.removeCallbacks(poll)
            handler.postDelayed(poll, POLL_MS)
        }
    }

    fun remove(displayId: Int) {
        handler.post {
            if (active.remove(displayId)) update()
        }
    }

    fun clear() {
        handler.post {
            active.clear()
            update()
            handler.removeCallbacks(poll)
        }
    }

    private fun update() {
        lastMainOn = mainDisplayOn()
        if (active.isEmpty() || lastMainOn) {
            attempts = MAX_ATTEMPTS
            releaseFocusDisplay()
        } else if (focusDisplay == null && attempts > 0) {
            attempts--
            createFocusDisplay()
        }
    }

    private fun createFocusDisplay() {
        val reader = runCatching {
            ImageReader.newInstance(FOCUS_WIDTH, FOCUS_HEIGHT, PixelFormat.RGBA_8888, 2)
        }.getOrNull() ?: return
        var virtual: VirtualDisplay? = null
        try {
            val flags = FOCUS_DISPLAY_FLAGS
            virtual = displayManager?.createVirtualDisplay(
                FOCUS_DISPLAY_NAME, FOCUS_WIDTH, FOCUS_HEIGHT, FOCUS_DPI, reader.surface, flags
            ) ?: throw IllegalStateException("DisplayManager unavailable")
            val id = virtual.display.displayId
            check(id > Display.DEFAULT_DISPLAY && !mainDisplayOn())
            val intent = Intent().setClassName(
                BuildConfig.APPLICATION_ID,
                ScreenOffFocusActivity::class.java.name
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(id)
            val pending = PendingIntent.getActivity(
                context.createDisplayContext(virtual.display), id, intent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            pending.send(context, 0, null, null, null, null, options.toBundle())
            focusReader = reader
            focusDisplay = virtual
        } catch (_: Throwable) {
            runCatching { virtual?.release() }
            reader.close()
        }
    }

    private fun releaseFocusDisplay() {
        val old = focusDisplay
        focusDisplay = null
        runCatching { old?.release() }
        focusReader?.close()
        focusReader = null
    }

    private fun mainDisplayOn(): Boolean {
        val state = runCatching { displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull()
        return when (state) {
            Display.STATE_ON, Display.STATE_VR, Display.STATE_ON_SUSPEND -> true
            Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> false
            else -> runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive == true }
                .getOrDefault(true)
        }
    }

    companion object {
        private const val POLL_MS = 300L
        private const val MAX_ATTEMPTS = 2
        private const val FOCUS_DISPLAY_NAME = "dsh-screen-off-focus"
        private const val FOCUS_WIDTH = 120
        private const val FOCUS_HEIGHT = 160
        private const val FOCUS_DPI = 160

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* hidden constants. The helper runs as shell/root;
        // if the OEM denies trusted-display creation, we keep the task display and report no focus aid.
        private const val FOCUS_DISPLAY_FLAGS =
            (1 shl 0) or (1 shl 3) or (1 shl 6) or (1 shl 8) or
            (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 14)
    }
}
