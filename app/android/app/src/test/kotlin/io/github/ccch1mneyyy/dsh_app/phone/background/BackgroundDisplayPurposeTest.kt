package io.github.ccch1mneyyy.dsh_app.phone.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDisplayPurposeTest {
    @Test fun taskUsesMikaCompatibleIndependentDisplayFlagsOnAndroid14() {
        val flags = BackgroundDisplayPurpose.TASK.flags(sdkInt = 34)
        assertTrue(flags and (1 shl 10) != 0) // TRUSTED
        assertTrue(flags and (1 shl 11) != 0) // OWN_DISPLAY_GROUP
        assertTrue(flags and (1 shl 12) != 0) // ALWAYS_UNLOCKED
        assertTrue(flags and (1 shl 14) != 0) // OWN_FOCUS
        assertTrue(flags and (1 shl 16) != 0) // STEAL_TOP_FOCUS_DISABLED
        assertEquals(0, flags and (1 shl 8)) // task content is not destroyed on display removal
    }

    @Test fun taskOmitsAndroid13PowerGroupFlagsBeforeApi33() {
        val flags = BackgroundDisplayPurpose.TASK.flags(sdkInt = 32)
        assertEquals(0, flags and (1 shl 10))
        assertEquals(0, flags and (1 shl 11))
        assertEquals(0, flags and (1 shl 12))
    }

    @Test fun maintenanceDisplaysRemainDisposableAndDoNotRequestTrustedGroup() {
        val selfCheck = BackgroundDisplayPurpose.TARGET_SELF_CHECK.flags(sdkInt = 34)
        val inputProbe = BackgroundDisplayPurpose.INPUT_PROBE.flags(sdkInt = 34)
        assertTrue(selfCheck and (1 shl 8) != 0)
        assertTrue(inputProbe and (1 shl 8) != 0)
        assertTrue(inputProbe and (1 shl 1) != 0)
        assertEquals(0, selfCheck and (1 shl 10))
        assertEquals(0, inputProbe and (1 shl 10))
    }
}
