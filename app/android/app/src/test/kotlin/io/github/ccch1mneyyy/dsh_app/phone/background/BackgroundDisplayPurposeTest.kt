package io.github.ccch1mneyyy.dsh_app.phone.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDisplayPurposeTest {
    @Test fun taskUsesTrustedIndependentGroupAndDoesNotDestroyContent() {
        val flags = BackgroundDisplayPurpose.TASK.flags(sdkInt = 34)
        assertTrue(flags and (1 shl 10) != 0)
        assertTrue(flags and (1 shl 11) != 0)
        assertTrue(flags and (1 shl 12) != 0)
        assertTrue(flags and (1 shl 14) != 0)
        assertTrue(flags and (1 shl 16) != 0)
        assertEquals(0, flags and (1 shl 8))
    }

    @Test fun focusDisplayMayHoldTopFocus() {
        val flags = BackgroundDisplayPurpose.SCREEN_OFF_FOCUS.flags(sdkInt = 34)
        assertTrue(flags and (1 shl 10) != 0)
        assertTrue(flags and (1 shl 11) != 0)
        assertTrue(flags and (1 shl 12) != 0)
        assertTrue(flags and (1 shl 14) != 0)
        assertEquals(0, flags and (1 shl 16))
        assertTrue(flags and (1 shl 8) != 0)
    }

    @Test fun maintenanceDisplaysAreDisposable() {
        val selfCheck = BackgroundDisplayPurpose.TARGET_SELF_CHECK.flags(sdkInt = 34)
        val inputProbe = BackgroundDisplayPurpose.INPUT_PROBE.flags(sdkInt = 34)
        assertTrue(selfCheck and (1 shl 8) != 0)
        assertTrue(inputProbe and (1 shl 8) != 0)
        assertTrue(inputProbe and (1 shl 1) != 0)
        assertTrue(selfCheck and (1 shl 16) != 0)
        assertTrue(inputProbe and (1 shl 16) != 0)
    }

    @Test fun independentDisplayGroupFlagsAreOmittedBeforeAndroid13() {
        val flags = BackgroundDisplayPurpose.TASK.flags(sdkInt = 32)
        assertEquals(0, flags and (1 shl 10))
        assertEquals(0, flags and (1 shl 11))
        assertEquals(0, flags and (1 shl 12))
        assertEquals(0, flags and (1 shl 14))
        assertEquals(0, flags and (1 shl 16))
    }

    @Test fun android13HasPowerGroupButNotAndroid14FocusFlags() {
        val flags = BackgroundDisplayPurpose.TASK.flags(sdkInt = 33)
        assertTrue(flags and (1 shl 10) != 0)
        assertTrue(flags and (1 shl 11) != 0)
        assertTrue(flags and (1 shl 12) != 0)
        assertEquals(0, flags and (1 shl 14))
        assertEquals(0, flags and (1 shl 16))
    }
}
