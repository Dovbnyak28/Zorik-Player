package app.zorik.player.player

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
class PartialCpuWakeLockTest {
    private val lock = PartialCpuWakeLock(ApplicationProvider.getApplicationContext(), "ZorikPlayer:test")

    @Test fun `a hold takes one partial wake lock under its tag`() {
        lock.hold(60_000)
        val taken = requireNotNull(ShadowPowerManager.getLatestWakeLock())
        assertEquals("ZorikPlayer:test", shadowOf(taken).tag)
        assertTrue(taken.isHeld)
        assertFalse(shadowOf(taken).isReferenceCounted)
        lock.hold(30_000)
        assertTrue("A second hold reuses the lock", taken === ShadowPowerManager.getLatestWakeLock())
    }

    @Test fun `one release lets go however many holds came before it`() {
        lock.hold(60_000)
        lock.hold(60_000)
        lock.release()
        assertFalse(requireNotNull(ShadowPowerManager.getLatestWakeLock()).isHeld)
        lock.release()
    }

    @Test fun `release before any hold is harmless`() {
        lock.release()
        assertEquals(null, ShadowPowerManager.getLatestWakeLock()?.takeIf { shadowOf(it).tag == "ZorikPlayer:test" })
    }
}
