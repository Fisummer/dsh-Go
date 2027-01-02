package io.github.ccch1mneyyy.dsh_app.phone.background

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.File

/**
 * Device-test entry executed by adb shell as UID 2000.
 * This exercises the production shell caller identity, unlike adoptShellPermissionIdentity()
 * inside an app-UID instrumentation process.
 *
 * Args: stop-file path, maximum hold duration in milliseconds.
 */
object ScreenOffFocusProbeMain {
    @JvmStatic
    @SuppressLint("PrivateApi")
    fun main(args: Array<String>) {
        if (Looper.myLooper() == null) Looper.prepareMainLooper()
        if (Process.myUid() != PrivilegedShellContext.SHELL_UID) {
            System.err.println("DSH_FOCUS_ERROR wrong_uid=${Process.myUid()}")
            System.err.flush()
            return
        }

        val stopFile = args.getOrNull(0)?.let(::File)
        val holdMs = args.getOrNull(1)?.toLongOrNull()?.coerceIn(1_000L, 60_000L) ?: 30_000L
        val shell = PrivilegedShellContext.wrapIfShell(systemContext())

        // Start this process while the device is still interactive. It waits here for the
        // physical default display to turn off, avoiding UiAutomation shell calls after screen-off.
        val screenOffDeadline = SystemClock.uptimeMillis() + 30_000L
        while (MainDisplayState.isOn(shell) && stopFile?.exists() != true &&
            SystemClock.uptimeMillis() < screenOffDeadline
        ) {
            SystemClock.sleep(100L)
        }
        if (MainDisplayState.isOn(shell) || stopFile?.exists() == true) {
            System.err.println("DSH_FOCUS_ERROR screen_off_not_observed uid=${Process.myUid()}")
            System.err.flush()
            return
        }
        val awake = DisplayAwake(
            poke = { _, _ -> },
            mainOn = { MainDisplayState.isOn(shell) },
        )
        val holder = ScreenOffFocus.Companion.PlatformHolder(
            privileged = shell,
            awake = awake,
            topPackage = ::topPackage,
            prepareDisplay = { _, _ -> },
            appPackage = Proto.APP_PACKAGE,
        )

        val displayId = try {
            holder.open()
        } catch (t: Throwable) {
            System.err.println("DSH_FOCUS_ERROR open=${t.javaClass.simpleName}:${t.message}")
            System.err.flush()
            null
        }
        if (displayId == null) {
            System.err.println("DSH_FOCUS_ERROR focus_activity_not_confirmed")
            System.err.flush()
            return
        }

        System.out.println("DSH_FOCUS_MOUNTED uid=${Process.myUid()} pid=${Process.myPid()} displayId=$displayId")
        System.out.flush()
        try {
            val deadline = SystemClock.uptimeMillis() + holdMs
            while (SystemClock.uptimeMillis() < deadline) {
                if (MainDisplayState.isOn(shell) || stopFile?.exists() == true) break
                SystemClock.sleep(200L)
            }
        } finally {
            runCatching { holder.close(displayId) }
            runCatching { stopFile?.delete() }
            System.out.println("DSH_FOCUS_RELEASED displayId=$displayId")
            System.out.flush()
            runCatching { Looper.myLooper()?.quitSafely() }
        }
    }

    private fun topPackage(displayId: Int): String? = runCatching {
        val manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val method = manager.javaClass.methods.first {
            it.name == "getAllRootTaskInfosOnDisplay" && it.parameterTypes.size == 1
        }
        val rows = method.invoke(manager, displayId) as? List<*> ?: return@runCatching null
        val root = rows.firstOrNull() ?: return@runCatching null
        val type = Class.forName("android.app.ActivityTaskManager\$RootTaskInfo")
        (type.getField("topActivity").get(root) as? android.content.ComponentName)?.packageName
    }.getOrNull()

    @SuppressLint("PrivateApi")
    private fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(thread) as Context
    }
}
