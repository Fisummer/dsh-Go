package io.github.ccch1mneyyy.dsh_app.phone.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDisplayPurposeTest {
    @Test fun taskSurvivesRemovalAndScreenOffFocusAlonePermitsTopFocus() {
        val base = setOf(
            "PUBLIC",
            "OWN_CONTENT_ONLY",
            "SUPPORTS_TOUCH",
            "TRUSTED",
            "OWN_DISPLAY_GROUP",
            "ALWAYS_UNLOCKED",
            "TOUCH_FEEDBACK_DISABLED",
            "OWN_FOCUS",
        )
        val noSteal = "STEAL_TOP_FOCUS_DISABLED"
        val destroy = "DESTROY_CONTENT_ON_REMOVAL"
        val presentation = "PRESENTATION"
        val all = base + noSteal + destroy + presentation
        val values = all.mapIndexed { index, name -> name to (1 shl index) }.toMap()
        fun check(purpose: BackgroundDisplayPurpose, expected: Set<String>) {
            val resolved = mutableSetOf<String>()
            val flags = purpose.flags { name -> resolved.add(name); values.getValue(name) }
            assertEquals(expected, resolved)
            assertEquals(expected.sumOf(values::getValue), flags)
        }
        val isolated = base + noSteal
        check(BackgroundDisplayPurpose.TASK, isolated)
        check(BackgroundDisplayPurpose.TARGET_SELF_CHECK, isolated + destroy)
        check(BackgroundDisplayPurpose.INPUT_PROBE, isolated + destroy + presentation)
        check(BackgroundDisplayPurpose.SCREEN_OFF_FOCUS, base + destroy)
        assertFalse("STEAL_TOP_FOCUS_DISABLED" in mutableSetOf<String>().also { seen ->
            BackgroundDisplayPurpose.SCREEN_OFF_FOCUS.flags { seen.add(it); 1 }
        })
        assertTrue("ALWAYS_UNLOCKED" in base && "OWN_DISPLAY_GROUP" in base)
    }
}
