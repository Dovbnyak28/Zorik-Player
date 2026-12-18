package app.zorik.player.ui

import android.app.Application
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every sentence that puts a count in front of a word, so the word has to agree with the count.
 * These were plain strings with one fixed form, chosen for some count the author pictured, and
 * every other count read wrong:
 * - a backup import told the user "Імпортовано: 1 плейлисти" (or "Imported: 1 playlists");
 * - one that hit the limit said "Не додано: 2 плейлистів";
 * - the icon-pack check said "із 1 зразків";
 * - TalkBack read the player's level buttons as "зараз 1 відсотків".
 *
 * As in [app.zorik.player.ui.home.HomeStatPluralsTest], the counts that matter are 21 and 22.
 * Ukrainian and Russian take the singular and the "few" form there, which an English-shaped
 * one/other pair gets wrong.
 */
@RunWith(RobolectricTestRunner::class)
class CountedPhrasesPluralsTest {

    private val resources: Resources
        get() = ApplicationProvider.getApplicationContext<Application>().resources

    /** [count] picks the form; with no [args] it is also the only number in the text. */
    private fun plural(id: Int, count: Int, vararg args: Any): String = when {
        args.isEmpty() -> resources.getQuantityString(id, count, count)
        else -> resources.getQuantityString(id, count, *args)
    }

    private fun importSummary(playlists: Int, favorites: Int): String = resources.getString(
        R.string.settings_data_import_summary,
        plural(R.plurals.settings_data_import_playlists, playlists),
        plural(R.plurals.settings_data_import_favorites, favorites),
    )

    /** The diagnostics line names each count before it, as Ukrainian and Russian already did. */
    private fun routeLine(): String = resources.getString(R.string.settings_diagnostics_route_line, "Cast", 1, 1, 0)

    @Test
    @Config(qualifiers = "uk")
    fun `ukrainian backup import counts agree with their nouns`() {
        assertEquals("Імпортовано: 1 плейлист, 21 улюблений", importSummary(1, 21))
        assertEquals("Імпортовано: 2 плейлисти, 3 улюблені", importSummary(2, 3))
        assertEquals("Імпортовано: 5 плейлистів, 0 улюблених", importSummary(5, 0))
        assertEquals("22 плейлисти", plural(R.plurals.settings_data_import_playlists, 22))
        assertEquals("11 улюблених", plural(R.plurals.settings_data_import_favorites, 11))

        assertEquals(
            "Не додано: 1 плейлист — досягнуто ліміту 10 збережених джерел.",
            plural(R.plurals.settings_data_import_limit, 1, 1, 10),
        )
        assertEquals(
            "Не додано: 2 плейлисти — досягнуто ліміту 10 збережених джерел.",
            plural(R.plurals.settings_data_import_limit, 2, 2, 10),
        )
        assertEquals(
            "Можна зберегти до 10 плейлистів. Видаліть один, перш ніж додавати інший.",
            plural(R.plurals.playlist_sources_limit, 10),
        )
    }

    @Test
    @Config(qualifiers = "uk")
    fun `ukrainian level buttons read the percentage as TalkBack would say it`() {
        assertEquals("Зменшити гучність, зараз 1 відсоток", plural(R.plurals.player_volume_decrease, 1))
        assertEquals("Збільшити гучність, зараз 21 відсоток", plural(R.plurals.player_volume_increase, 21))
        assertEquals("Зменшити яскравість, зараз 42 відсотки", plural(R.plurals.player_brightness_decrease, 42))
        assertEquals("Збільшити яскравість, зараз 100 відсотків", plural(R.plurals.player_brightness_increase, 100))
    }

    @Test
    @Config(qualifiers = "uk")
    fun `ukrainian icon pack check agrees with its sample count`() {
        assertEquals(
            "Знайдено: 1 із 1 зразка\nКаналів без tvg-id: 0",
            plural(R.plurals.icon_pack_check_summary, 1, 1, 1, 0),
        )
        assertEquals(
            "Знайдено: 4 із 6 зразків\nКаналів без tvg-id: 12",
            plural(R.plurals.icon_pack_check_summary, 6, 4, 6, 12),
        )
    }

    @Test
    @Config(qualifiers = "ru")
    fun `russian counts agree too`() {
        assertEquals("Импортировано: 1 плейлист, 2 избранных", importSummary(1, 2))
        assertEquals("Импортировано: 22 плейлиста, 21 избранный", importSummary(22, 21))
        assertEquals(
            "Не добавлено: 3 плейлиста — достигнут лимит 10 сохранённых источников.",
            plural(R.plurals.settings_data_import_limit, 3, 3, 10),
        )
        assertEquals("Уменьшить громкость, сейчас 2 процента", plural(R.plurals.player_volume_decrease, 2))
        assertEquals(
            "Найдено: 0 из 1 образца\nКаналов без tvg-id: 3",
            plural(R.plurals.icon_pack_check_summary, 1, 0, 1, 3),
        )
    }

    @Test
    @Config(qualifiers = "en")
    fun `english distinguishes the singular`() {
        assertEquals("Imported: 1 playlist, 1 favorite", importSummary(1, 1))
        assertEquals("Imported: 2 playlists, 0 favorites", importSummary(2, 0))
        assertEquals(
            "Not added: 1 playlist — the limit of 10 saved sources was reached.",
            plural(R.plurals.settings_data_import_limit, 1, 1, 10),
        )
        assertEquals("Decrease volume, currently 1 percent", plural(R.plurals.player_volume_decrease, 1))
        assertEquals(
            "Found: 1 of 1 sample\nChannels without tvg-id: 0",
            plural(R.plurals.icon_pack_check_summary, 1, 1, 1, 0),
        )
        assertEquals("Cast: attempted 1, played 1, failed 0", routeLine())
    }

    @Test
    @Config(qualifiers = "es")
    fun `spanish distinguishes the singular`() {
        assertEquals("Importado: 1 lista, 1 favorito", importSummary(1, 1))
        assertEquals(
            "No añadida: 1 lista — se alcanzó el límite de 10 fuentes guardadas.",
            plural(R.plurals.settings_data_import_limit, 1, 1, 10),
        )
        assertEquals(
            "Encontrados: 1 de 1 muestra\nCanales sin tvg-id: 0",
            plural(R.plurals.icon_pack_check_summary, 1, 1, 1, 0),
        )
        assertEquals("Cast: intentos 1, reproducidos 1, fallidos 0", routeLine())
    }
}
