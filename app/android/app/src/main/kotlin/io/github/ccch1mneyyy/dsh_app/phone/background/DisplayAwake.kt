package io.github.ccch1mneyyy.dsh_app.phone.background

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.Display
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Keeps `OWN_DISPLAY_GROUP` virtual displays awake without touching `DEFAULT_DISPLAY_GROUP` (0).
 * Injected InputManager events do not count as PowerManager user activity, so an isolated
 * virtual display group would otherwise hit the screen-off timeout, stop SurfaceFlinger
 * composition, and reject input.
 */
internal class DisplayAwake(
    private val poke: (Int, Long) -> Unit,
    private val wake: (Int, Long) -> Boolean = { _, _ -> false },
    private val mainOn: () -> Boolean = { true },
    private val nowMs: () -> Long = SystemClock::uptimeMillis,
    private val sleepMs: (Long) -> Unit = { ms -> if (ms > 0L) Thread.sleep(ms) },
    private val settleMs: Long = SETTLE_MS,
    private val schedule: ((() -> Unit) -> AutoCloseable)? = null,
) {
    private val lock = Any()
    private val ids = LinkedHashSet<Int>()
    private val wokenAt = HashMap<Int, Long>()
    private var wasMainOn = true
    private var loop: AutoCloseable? = null

    private val defaultScheduler by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "dsh-vd-awake").apply { isDaemon = true }
        }
    }

    fun add(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        val startLoop = synchronized(lock) {
            val wasEmpty = ids.isEmpty()
            ids.add(displayId)
            wasEmpty && loop == null
        }
        if (startLoop) startPeriodic()
        runCatching { poke(displayId, nowMs()) }
    }

    fun remove(displayId: Int) {
        val stop = synchronized(lock) {
            ids.remove(displayId)
            wokenAt.remove(displayId)
            if (ids.isEmpty()) loop.also { loop = null } else null
        }
        runCatching { stop?.close() }
    }

    /**
     * Ensures a tracked virtual display's power group is awake and settled before input injection
     * or activity launch when the physical main screen is off.
     */
    fun beforeUse(displayId: Int) {
        synchronized(lock) {
            if (displayId !in ids) return
        }
        val on = runCatching { mainOn() }.getOrDefault(true)
        var alreadyWokenAt: Long? = null
        val shouldWake = synchronized(lock) {
            if (displayId !in ids) return
            if (on) {
                wokenAt.clear()
                wasMainOn = true
                return
            }
            if (wasMainOn) {
                wokenAt.clear()
                wasMainOn = false
            }
            alreadyWokenAt = wokenAt[displayId]
            alreadyWokenAt == null
        }
        if (shouldWake) {
            val stamp = nowMs()
            val ok = runCatching { wake(displayId, stamp) }.getOrDefault(false)
            if (!ok) return
            synchronized(lock) {
                if (displayId in ids && !wasMainOn) wokenAt.putIfAbsent(displayId, stamp)
            }
            if (settleMs > 0L) sleepMs(settleMs)
            return
        }
        val since = alreadyWokenAt ?: return
        val remaining = settleMs - (nowMs() - since)
        if (remaining > 0L) sleepMs(remaining)
    }

    fun tick() {
        val on = runCatching { mainOn() }.getOrDefault(true)
        val snapshot: List<Int>
        val toWake: List<Int>
        synchronized(lock) {
            if (ids.isEmpty()) return
            if (on) {
                wokenAt.clear()
                wasMainOn = true
                toWake = emptyList()
            } else {
                if (wasMainOn) {
                    wokenAt.clear()
                    wasMainOn = false
                }
                toWake = ids.filter { it !in wokenAt }
            }
            snapshot = ids.toList()
        }
        for (id in toWake) {
            val stamp = nowMs()
            if (runCatching { wake(id, stamp) }.getOrDefault(false)) {
                synchronized(lock) {
                    if (id in ids && !wasMainOn) wokenAt.putIfAbsent(id, stamp)
                }
            }
        }
        for (id in snapshot) {
            runCatching { poke(id, nowMs()) }
        }
    }

    fun clear() {
        val stop = synchronized(lock) {
            ids.clear()
            wokenAt.clear()
            wasMainOn = true
            loop.also { loop = null }
        }
        runCatching { stop?.close() }
    }

    private fun startPeriodic() {
        val custom = schedule
        val handle = if (custom != null) {
            custom(::tick)
        } else {
            val future: ScheduledFuture<*> = defaultScheduler.scheduleAtFixedRate(
                { runCatching { tick() } },
                PERIOD_MS,
                PERIOD_MS,
                TimeUnit.MILLISECONDS,
            )
            AutoCloseable { future.cancel(false) }
        }
        val orphan = synchronized(lock) {
            if (ids.isEmpty() || loop != null) handle else {
                loop = handle
                null
            }
        }
        runCatching { orphan?.close() }
    }

    companion object {
        const val PERIOD_MS = 4_000L
        const val SETTLE_MS = 500L
        private const val DEFAULT_DISPLAY_GROUP = 0
        private const val USER_ACTIVITY_EVENT_TOUCH = 2

        /**
         * Never poke `DEFAULT_DISPLAY_GROUP` (0), even if `OWN_DISPLAY_GROUP` was requested and a
         * vendor ROM ignored the flag, otherwise `userActivity` would keep the physical screen on.
         */
        fun needed(flags: Int, ownGroupFlag: Int, groupId: Int?): Boolean =
            ownGroupFlag != 0 && (flags and ownGroupFlag) != 0 && groupId != DEFAULT_DISPLAY_GROUP

        @SuppressLint("PrivateApi")
        fun queryDisplayGroupId(displayId: Int): Int? = runCatching {
            val global = Class.forName("android.hardware.display.DisplayManagerGlobal")
                .getMethod("getInstance")
                .invoke(null) ?: return@runCatching null
            val info = global.javaClass
                .getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
                .invoke(global, displayId) ?: return@runCatching null
            info.javaClass.getField("displayGroupId").getInt(info)
        }.getOrNull()

        /** Uses only Android 12+'s 4-arg per-display `userActivity`; never falls back to 3-arg. */
        fun pokePowerUserActivity(powerService: Any?, displayId: Int, nowMs: Long) {
            if (powerService == null || displayId <= Display.DEFAULT_DISPLAY) return
            runCatching {
                powerService.javaClass.getMethod(
                    "userActivity",
                    Int::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(powerService, displayId, nowMs, USER_ACTIVITY_EVENT_TOUCH, 0)
            }
        }
    }
}
