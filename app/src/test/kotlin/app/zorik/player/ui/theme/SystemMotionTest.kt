package app.zorik.player.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemMotionTest {

    @Test
    fun `zero animator scale disables decorative motion`() {
        assertFalse(systemMotionEnabled(0f))
        assertTrue(systemMotionEnabled(0.5f))
        assertTrue(systemMotionEnabled(1f))
    }
}
