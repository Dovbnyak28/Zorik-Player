package app.zorik.player.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginRejectionPolicyTest {
    @Test
    fun `not found and gone mean the stream is not there`() {
        assertTrue(OriginRejectionPolicy.isDefinitive(404))
        assertTrue(OriginRejectionPolicy.isDefinitive(410))
    }

    /** 401 and 403 are also a one-connection account still closing the previous connection;
     * the others are transient by definition. All of them keep the normal reload budget. */
    @Test
    fun `auth, rate limit, timeout and server errors keep retrying`() {
        listOf(401, 403, 408, 429, 500, 502, 503, 504).forEach { code ->
            assertFalse("HTTP $code", OriginRejectionPolicy.isDefinitive(code))
        }
    }
}
