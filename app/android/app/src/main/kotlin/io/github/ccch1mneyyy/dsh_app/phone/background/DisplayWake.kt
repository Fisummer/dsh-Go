package io.github.ccch1mneyyy.dsh_app.phone.background

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.SystemClock
import android.view.Display
import java.lang.reflect.Method

/**
 * Per-display power-group wake (`IPowerManager.wakeUpWithDisplayId`).
 * Locking the phone puts every display group to sleep so InputDispatcher drops touches on
 * virtual displays too; `userActivity` alone cannot wake a sleeping group. When the per-display
 * method is absent on older ROMs we return false without falling back to global `wakeUp`, keeping
 * the user's physical screen dark.
 */
internal class DisplayWake(
    private val service: Any,
    private val packageName: String,
) {
    private val method: Method? = runCatching {
        // Prefer the AIDL interface on Android. Fall back to the supplied service class so
        // deterministic JVM fakes can exercise the same invocation contract.
        val signature = arrayOf(
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        val aidl = runCatching { Class.forName("android.os.IPowerManager") }.getOrNull()
        val candidate = if (aidl != null && aidl.isInstance(service)) {
            aidl.methods.firstOrNull {
                it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(signature)
            } ?: aidl.declaredMethods.firstOrNull {
                it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(signature)
            }
        } else {
            service.javaClass.methods.firstOrNull {
                it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(signature)
            } ?: service.javaClass.declaredMethods.firstOrNull {
                it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(signature)
            }
        } ?: throw NoSuchMethodException("wakeUpWithDisplayId")
        runCatching { candidate.isAccessible = true }
        candidate
    }.getOrNull()

    val available: Boolean get() = method != null

    fun wake(displayId: Int, nowMs: Long = SystemClock.uptimeMillis()): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        val target = method ?: return false
        return runCatching {
            target.invoke(service, nowMs, WAKE_REASON_APPLICATION, DETAILS, packageName, displayId)
            true
        }.getOrDefault(false)
    }

    companion object {
        internal const val WAKE_REASON_APPLICATION = 2
        internal const val DETAILS = "dsh:virtual-display"

        @SuppressLint("PrivateApi")
        fun powerService(): Any? = runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "power") as? IBinder ?: return@runCatching null
            Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
        }.getOrNull()

        fun fromServiceManager(packageName: String): DisplayWake? =
            powerService()?.let { DisplayWake(it, packageName) }
    }
}
