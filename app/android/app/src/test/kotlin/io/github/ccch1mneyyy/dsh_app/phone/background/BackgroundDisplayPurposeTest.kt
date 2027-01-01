package io.github.ccch1mneyyy.dsh_app.phone.background

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundDisplayPurposeTest {
    @Test fun taskSurvivesRemovalAndBothMaintenancePathsKeepTheirOriginalFlags() {
        val base = setOf("PUBLIC", "OWN_CONTENT_ONLY", "SUPPORTS_TOUCH", "TRUSTED", "OWN_FOCUS", "STEAL_TOP_FOCUS_DISABLED")
        val taskPower = setOf("OWN_DISPLAY_GROUP", "ALWAYS_UNLOCKED")
        val common = base + taskPower
        val destroy = "DESTROY_CONTENT_ON_REMOVAL"
        val presentation = "PRESENTATION"
        val values = (common + destroy + presentation).mapIndexed { index, name -> name to (1 shl index) }.toMap()
        fun check(purpose: BackgroundDisplayPurpose, expected: Set<String>) {
            val resolved = mutableSetOf<String>()
            val flags = purpose.flags({ name -> resolved.add(name); values.getValue(name) }, sdkInt = 33)
            assertEquals(expected, resolved)
            assertEquals(expected.sumOf(values::getValue), flags)
        }
        check(BackgroundDisplayPurpose.TASK, common)
        check(BackgroundDisplayPurpose.TARGET_SELF_CHECK, base + destroy)
        check(BackgroundDisplayPurpose.INPUT_PROBE, base + destroy + presentation)
    }
    
    @Test fun taskOmitsIndependentPowerGroupFlagsBeforeAndroid13() {
        val resolved = mutableListOf<String>()
        BackgroundDisplayPurpose.TASK.flags({ resolved += it; 1 }, sdkInt = 32)
        assertEquals(false, "OWN_DISPLAY_GROUP" in resolved)
        assertEquals(false, "ALWAYS_UNLOCKED" in resolved)
    }
}
