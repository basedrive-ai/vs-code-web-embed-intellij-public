package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When the plugin turns on in-process mode by itself ([InProcessMode.defaultApplies]). */
class InProcessModeTest {

    private fun applies(
        appliedBefore: Boolean = false, declined: Boolean = false, outOfProcessNextStart: Boolean = true, propertySet: Boolean = false,
    ) = InProcessMode.defaultApplies(appliedBefore, declined, outOfProcessNextStart, propertySet)

    @Test
    fun `an IDE as JetBrains ships it gets in-process mode`() {
        assertTrue(applies())
    }

    @Test
    fun `only once - whatever the key is set to afterwards is left alone`() {
        assertFalse(applies(appliedBefore = true))
    }

    @Test
    fun `not for someone who said no to the offer of the first beta`() {
        assertFalse(applies(declined = true))
    }

    @Test
    fun `nothing to do where the key is off already, or where a system property decides`() {
        assertFalse(applies(outOfProcessNextStart = false))
        assertFalse(applies(propertySet = true))
    }
}
