package app.zorik.player.data.icons

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The explicit user reset: a permanent 404 is otherwise remembered for a week. */
@RunWith(RobolectricTestRunner::class)
class IconFailureStoreResetTest {
    private val application: Application get() = ApplicationProvider.getApplicationContext()
    private val preferences get() = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Before fun resetFixture() {
        preferences.edit().clear().commit()
    }

    @Test fun `clearing all failures forgets every record but keeps the schema version`() {
        val store = IconFailureStore(application)
        store.recordFailure(PERMANENT_URL, isPermanent = true, nowMillis = NOW)
        store.recordFailure(TRANSIENT_URL, isPermanent = false, nowMillis = NOW)
        val schemaVersion = preferences.getInt(SCHEMA_VERSION_KEY, -1)
        assertTrue(store.shouldSkip(PERMANENT_URL, NOW))

        store.clearAllFailures()

        assertFalse(store.shouldSkip(PERMANENT_URL, NOW))
        assertFalse(store.shouldSkip(TRANSIENT_URL, NOW))
        val restarted = IconFailureStore(application)
        assertFalse("a restart must not bring the 404 back", restarted.shouldSkip(PERMANENT_URL, NOW))
        // Without the marker the next start would run the one-time migration again.
        assertTrue(schemaVersion > 0)
        assertEquals(schemaVersion, preferences.getInt(SCHEMA_VERSION_KEY, -1))
    }

    private companion object {
        const val PREFS_NAME = "zorik_icon_failures"
        const val SCHEMA_VERSION_KEY = "__schema_version__"
        const val PERMANENT_URL = "https://logos.example/missing.png"
        const val TRANSIENT_URL = "https://logos.example/flaky.png"
        const val NOW = 1_000_000L
    }
}
