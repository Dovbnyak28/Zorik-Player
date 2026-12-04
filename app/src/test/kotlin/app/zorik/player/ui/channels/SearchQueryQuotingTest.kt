package app.zorik.player.ui.channels

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android's resource compiler treats an unescaped `"` in a string as a delimiter and drops it, so
 * `No channels match "%1$s"` reached the screen as `No channels match news` - the quotes that set
 * the user's own words apart were never shown. Directional quotes are ordinary characters and
 * survive compilation; this pins the rendered text in every shipped language.
 */
@RunWith(RobolectricTestRunner::class)
class SearchQueryQuotingTest {

    private fun noResults(query: String): String =
        ApplicationProvider.getApplicationContext<Application>()
            .getString(R.string.channels_no_search_results, query)

    @Test
    @Config(qualifiers = "en")
    fun `english sets the query in quotes`() {
        assertEquals("No channels match “news”", noResults("news"))
    }

    @Test
    @Config(qualifiers = "es")
    fun `spanish sets the query in quotes`() {
        assertEquals("Ningún canal coincide con «noticias»", noResults("noticias"))
    }

    @Test
    @Config(qualifiers = "uk")
    fun `ukrainian sets the query in quotes`() {
        assertEquals("Немає каналів за запитом «новини»", noResults("новини"))
    }

    @Test
    @Config(qualifiers = "ru")
    fun `russian sets the query in quotes`() {
        assertEquals("Нет каналов по запросу «новости»", noResults("новости"))
    }
}
