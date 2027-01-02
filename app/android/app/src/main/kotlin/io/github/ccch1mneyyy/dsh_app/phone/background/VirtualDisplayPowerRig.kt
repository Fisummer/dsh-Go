package io.github.ccch1mneyyy.dsh_app.phone.background

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.IBinder
import android.os.Process
import android.view.Display
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Shared privileged keep-alive, per-display group wake, screen-off top-focus bridge, fullscreen
 * windowing mode setup, and targeted UID key injection for all owned virtual displays.
 */
internal class VirtualDisplayPowerRig(context: Context) {
    private val privileged: Context by lazy {
        if (Process.myUid() == Process.SHELL_UID) {
            context.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY)
        } else {
            context
        }
    }

    private val powerService: Any? by lazy { DisplayWake.powerService() }
    private val wake: DisplayWake? by lazy {
        val pkg = if (Process.myUid() == Process.SHELL_UID) "com.android.shell" else privileged.packageName
        powerService?.let { DisplayWake(it, pkg) }
    }
    private val ownGroupFlag: Int by lazy {
        runCatching {
            DisplayManager::class.java.getDeclaredField("VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP").getInt(null)
        }.getOrDefault(0)
    }
    private val windowManager: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "window") as? IBinder ?: return@runCatching null
            Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
        }.getOrNull()
    }
    private val taskManager: Any? by lazy {
        runCatching { Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null) }.getOrNull()
    }
    private val rootTasksMethod: Method? by lazy {
        runCatching {
            Class.forName("android.app.IActivityTaskManager")
                .getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
        }.getOrNull()
    }
    private val rootTaskInfoType: Class<*>? by lazy {
        runCatching { Class.forName("android.app.ActivityTaskManager\$RootTaskInfo") }.getOrNull()
    }
    private val activities: ActivityManager? by lazy { privileged.getSystemService(ActivityManager::class.java) }
    private val taskDisplayIdField by lazy {
        runCatching { ActivityManager.RunningTaskInfo::class.java.getField("displayId") }.getOrNull()
    }

    private val setDisplayIdMethod: Method by lazy { resolveSetDisplayIdMethod() }

    @SuppressLint("BlockedPrivateApi")
    private fun resolveSetDisplayIdMethod(): Method =
        InputEvent::class.java.getDeclaredMethod("setDisplayId", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
    private val inject2Method: Method by lazy {
        InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }
    private val inject3Method: Method? by lazy {
        runCatching {
            InputManager::class.java.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
    }

    private val awake = DisplayAwake(
        poke = { id, now -> DisplayAwake.pokePowerUserActivity(powerService, id, now) },
        wake = { id, now -> wake?.wake(id, now) == true },
        mainOn = { MainDisplayState.isOn(privileged) },
    )

    private val focusHolder by lazy {
        ScreenOffFocus.Companion.PlatformHolder(
            privileged = privileged,
            awake = awake,
            topPackage = ::queryTopPackage,
            prepareDisplay = { id, flags ->
                setFullscreenWindowingMode(id)
                setImePolicyHide(id)
                if (DisplayAwake.needed(flags, ownGroupFlag, DisplayAwake.queryDisplayGroupId(id))) {
                    awake.add(id)
                }
            },
        )
    }

    private val screenOffFocus = ScreenOffFocus(
        mainOn = { MainDisplayState.isOn(privileged) },
        openFocusDisplay = { focusHolder.open() },
        closeFocusDisplay = { focusHolder.close(it) },
    )

    val screenOffFocusDisplayId: Int?
        get() = screenOffFocus.currentFocusDisplayId

    fun syncScreenOffFocusNow() {
        screenOffFocus.sync()
    }

    fun onDisplayCreated(displayId: Int, flags: Int, trackScreenOffFocus: Boolean = true) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        setFullscreenWindowingMode(displayId)
        if (DisplayAwake.needed(flags, ownGroupFlag, DisplayAwake.queryDisplayGroupId(displayId))) {
            awake.add(displayId)
        }
        if (trackScreenOffFocus) {
            screenOffFocus.add(displayId)
        }
    }

    fun beforeUse(displayId: Int) {
        if (displayId > Display.DEFAULT_DISPLAY) awake.beforeUse(displayId)
    }

    fun onDisplayReleased(displayId: Int?) {
        if (displayId == null || displayId <= Display.DEFAULT_DISPLAY) return
        screenOffFocus.remove(displayId)
        awake.remove(displayId)
    }

    fun shutdown() {
        screenOffFocus.clear()
        awake.clear()
    }

    /**
     * Single-attempt injection: wakes the virtual display power group before initial DOWN events,
     * and targets virtual-display key events by UID on Android 13+ so keys still reach the virtual
     * display window when top focus sits on [ScreenOffFocusActivity] or is absent.
     */
    @Throws(ReflectiveOperationException::class)
    fun injectInput(
        manager: InputManager,
        event: InputEvent,
        displayId: Int,
        mode: Int,
        targetUid: Int? = null,
        beforeInvoke: (() -> Unit)? = null,
    ): Boolean {
        if (displayId > Display.DEFAULT_DISPLAY && isInitialAction(event)) {
            beforeUse(displayId)
        }
        try {
            setDisplayIdMethod.invoke(event, displayId)
            val uid = targetUid?.takeIf {
                displayId > Display.DEFAULT_DISPLAY && it > 0 && event is KeyEvent &&
                    isAppTargetedKey(event.keyCode)
            }
            val targeted = if (uid != null) inject3Method else null
            beforeInvoke?.invoke()
            return if (targeted != null) {
                targeted.invoke(manager, event, mode, uid) == true
            } else {
                inject2Method.invoke(manager, event, mode) == true
            }
        } catch (e: InvocationTargetException) {
            throw (e.targetException ?: e)
        }
    }

    private fun setFullscreenWindowingMode(displayId: Int) {
        val wm = windowManager ?: return
        runCatching {
            // WindowConfiguration.WINDOWING_MODE_FULLSCREEN == 1
            Class.forName("android.view.IWindowManager")
                .getMethod("setWindowingMode", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wm, displayId, 1)
        }
    }

    private fun setImePolicyHide(displayId: Int) {
        val wm = windowManager ?: return
        runCatching {
            Class.forName("android.view.IWindowManager")
                .getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wm, displayId, 2)
        }
    }

    private fun queryTopPackage(displayId: Int): String? {
        runCatching {
            val tm = taskManager
            val method = rootTasksMethod
            val infoType = rootTaskInfoType
            if (tm != null && method != null && infoType != null) {
                val rows = method.invoke(tm, displayId) as? List<*>
                val first = rows?.firstOrNull()
                val comp = first?.let { infoType.getField("topActivity").get(it) as? ComponentName }
                if (comp != null) return comp.packageName
            }
        }
        return runCatching {
            val field = taskDisplayIdField ?: return@runCatching null
            @Suppress("DEPRECATION")
            activities?.getRunningTasks(25)
                ?.firstOrNull { runCatching { field.getInt(it) }.getOrDefault(-1) == displayId }
                ?.topActivity?.packageName
        }.getOrNull()
    }

    companion object {
        internal fun isInitialAction(event: InputEvent): Boolean = when (event) {
            is MotionEvent -> event.actionMasked == MotionEvent.ACTION_DOWN
            is KeyEvent -> event.action == KeyEvent.ACTION_DOWN
            else -> true
        }

        internal fun isAppTargetedKey(keyCode: Int): Boolean =
            keyCode != KeyEvent.KEYCODE_HOME &&
                keyCode != KeyEvent.KEYCODE_APP_SWITCH &&
                keyCode != KeyEvent.KEYCODE_NOTIFICATION
    }
}
