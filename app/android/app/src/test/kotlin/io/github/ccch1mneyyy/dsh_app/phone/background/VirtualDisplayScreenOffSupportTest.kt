package io.github.ccch1mneyyy.dsh_app.phone.background

import android.view.Display
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayScreenOffSupportTest {

    @Test fun mainDisplayStateClassifiesInteractiveAndOffStatesAccurately() {
        assertEquals(true, MainDisplayState.isInteractiveState(Display.STATE_ON))
        assertEquals(true, MainDisplayState.isInteractiveState(Display.STATE_VR))
        assertEquals(true, MainDisplayState.isInteractiveState(Display.STATE_ON_SUSPEND))
        assertEquals(false, MainDisplayState.isInteractiveState(Display.STATE_OFF))
        assertEquals(false, MainDisplayState.isInteractiveState(Display.STATE_DOZE))
        assertEquals(false, MainDisplayState.isInteractiveState(Display.STATE_DOZE_SUSPEND))
        assertNull(MainDisplayState.isInteractiveState(Display.STATE_UNKNOWN))
    }

    @Test fun displayWakeWakesOnlySecondaryDisplaysAndNeverFallsBackToGlobalWake() {
        class PerDisplayPower {
            val calls = mutableListOf<List<Any?>>()
            @Suppress("unused")
            fun wakeUpWithDisplayId(time: Long, reason: Int, details: String, pkg: String, displayId: Int) {
                calls += listOf(time, reason, details, pkg, displayId)
            }
        }
        class LegacyGlobalPower {
            var globalWakeCalled = false
            @Suppress("unused")
            fun wakeUp(time: Long, reason: Int, details: String, pkg: String) {
                globalWakeCalled = true
            }
        }

        val perDisplay = PerDisplayPower()
        val wake = DisplayWake(perDisplay, "com.android.shell")
        assertTrue(wake.available)
        assertFalse(wake.wake(Display.DEFAULT_DISPLAY, 100L))
        assertFalse(wake.wake(-1, 100L))
        assertTrue(perDisplay.calls.isEmpty())

        assertTrue(wake.wake(7, 1234L))
        assertEquals(
            listOf(listOf<Any?>(1234L, DisplayWake.WAKE_REASON_APPLICATION, DisplayWake.DETAILS, "com.android.shell", 7)),
            perDisplay.calls,
        )

        val legacy = LegacyGlobalPower()
        val unsupported = DisplayWake(legacy, "com.android.shell")
        assertFalse(unsupported.available)
        assertFalse(unsupported.wake(7, 1234L))
        assertFalse(legacy.globalWakeCalled)
    }

    @Test fun displayAwakePokesOnlyNonDefaultGroupsAndSettlesOnScreenOffWake() {
        val ownGroupFlag = 1 shl 11
        assertFalse(DisplayAwake.needed(ownGroupFlag, ownGroupFlag, 0))
        assertFalse(DisplayAwake.needed(0, ownGroupFlag, 3))
        assertTrue(DisplayAwake.needed(ownGroupFlag, ownGroupFlag, 3))
        assertTrue(DisplayAwake.needed(ownGroupFlag, ownGroupFlag, null))

        class FakePower {
            val perDisplay = mutableListOf<List<Any>>()
            var globalCalled = false
            @Suppress("unused")
            fun userActivity(displayId: Int, time: Long, event: Int, flags: Int) {
                perDisplay += listOf(displayId, time, event, flags)
            }
            @Suppress("unused")
            fun userActivity(time: Long, event: Int, flags: Int) {
                globalCalled = true
            }
        }
        val power = FakePower()
        DisplayAwake.pokePowerUserActivity(power, Display.DEFAULT_DISPLAY, 50L)
        assertTrue(power.perDisplay.isEmpty())
        DisplayAwake.pokePowerUserActivity(power, 9, 99L)
        assertEquals(listOf(listOf<Any>(9, 99L, 2, 0)), power.perDisplay)
        assertFalse(power.globalCalled)

        var now = 1_000L
        var mainOn = true
        val pokes = mutableListOf<Pair<Int, Long>>()
        val wakes = mutableListOf<Pair<Int, Long>>()
        val sleeps = mutableListOf<Long>()
        var scheduledTick: (() -> Unit)? = null
        var closed = 0

        val awake = DisplayAwake(
            poke = { id, t -> pokes += id to t },
            wake = { id, t -> wakes += id to t; true },
            mainOn = { mainOn },
            nowMs = { now },
            sleepMs = { ms -> sleeps += ms; now += ms },
            settleMs = 500L,
            schedule = { tick ->
                scheduledTick = tick
                AutoCloseable { closed++ }
            },
        )

        awake.add(5)
        assertEquals(listOf(5 to 1_000L), pokes)
        awake.beforeUse(5)
        assertTrue(wakes.isEmpty())
        assertTrue(sleeps.isEmpty())

        // Physical screen turns off: first beforeUse wakes virtual display group and settles 500ms.
        mainOn = false
        now = 2_000L
        awake.beforeUse(5)
        assertEquals(listOf(5 to 2_000L), wakes)
        assertEquals(listOf(500L), sleeps)

        // Subsequent beforeUse in same screen-off cycle after settle window needs no second wake or sleep.
        now = 2_600L
        awake.beforeUse(5)
        assertEquals(1, wakes.size)
        assertEquals(1, sleeps.size)

        // Periodic tick keeps poking without redundant wake.
        scheduledTick?.invoke()
        assertEquals(1, wakes.size)
        assertEquals(2, pokes.size)

        // Screen turns back on, then off again: state resets so next screen-off wakes anew.
        mainOn = true
        scheduledTick?.invoke()
        mainOn = false
        now = 5_000L
        awake.beforeUse(5)
        assertEquals(2, wakes.size)
        assertEquals(listOf(500L, 500L), sleeps)

        awake.remove(5)
        assertEquals(1, closed)
    }

    @Test fun screenOffFocusOpensWhileScreenOffAndBoundsRetries() {
        var mainOn = true
        var nextId: Int? = 42
        val opened = mutableListOf<Int>()
        val closed = mutableListOf<Int>()
        var pollTick: (() -> Unit)? = null

        val focus = ScreenOffFocus(
            supported = true,
            mainOn = { mainOn },
            openFocusDisplay = {
                val id = nextId
                if (id != null) opened += id
                id
            },
            closeFocusDisplay = { closed += it },
            schedule = { tick ->
                pollTick = tick
                AutoCloseable {}
            },
        )

        focus.add(10)
        assertTrue(opened.isEmpty())

        // Main screen turns off while display 10 is active -> opens shared focus display 42.
        mainOn = false
        pollTick?.invoke()
        assertEquals(listOf(42), opened)
        assertTrue(closed.isEmpty())

        // Second task display shares the same focus display.
        focus.add(11)
        pollTick?.invoke()
        assertEquals(listOf(42), opened)

        // Main screen turns back on -> closes focus display immediately.
        mainOn = true
        pollTick?.invoke()
        assertEquals(listOf(42), closed)

        // Simulate ROM refusing background start: retries at most once (2 total attempts) until screen lights up.
        nextId = null
        var attempts = 0
        val failingFocus = ScreenOffFocus(
            supported = true,
            mainOn = { mainOn },
            openFocusDisplay = { attempts++; nextId },
            closeFocusDisplay = {},
            schedule = { tick -> pollTick = tick; AutoCloseable {} },
        )
        mainOn = false
        failingFocus.add(20)
        pollTick?.invoke()
        pollTick?.invoke()
        pollTick?.invoke()
        assertEquals(2, attempts)

        // Screen turning on resets the retry budget.
        mainOn = true
        pollTick?.invoke()
        mainOn = false
        pollTick?.invoke()
        assertEquals(3, attempts)
    }

    @Test fun keyTargetingRoutesAppKeysToVirtualDisplayUidAndLeavesSystemKeysGlobal() {
        assertTrue(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_BACK))
        assertTrue(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_ENTER))
        assertTrue(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_DEL))
        assertTrue(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_PASTE))
        assertFalse(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_HOME))
        assertFalse(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_APP_SWITCH))
        assertFalse(VirtualDisplayPowerRig.isAppTargetedKey(KeyEvent.KEYCODE_NOTIFICATION))
    }
}
