package app.zorik.player.playlist

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChannelPickerSearchTest {
    private val channels = listOf("Новини Київ", "España HD", "Кіно").mapIndexed { i, name ->
        M3uChannel(name, "https://example.test/$i")
    }

    @Test fun `blank query retains order and scrolls to the current session channel`() {
        assertEquals(ChannelPickerMatches(listOf(0, 1, 2), 2), ChannelPickerSearch.search(channels, "  ", channels[2]))
    }

    @Test fun `query trims once matches Unicode without case and preserves session indices`() {
        assertEquals(listOf(0), ChannelPickerSearch.search(channels, "  київ  ", null).positions)
        assertEquals(listOf(1), ChannelPickerSearch.search(channels, "ESPAÑA", null).positions)
        assertEquals(listOf(0), ChannelPickerSearch.search(channels.drop(1), "España", null).positions)
    }

    @Test fun `no matches and empty session have a safe initial scroll`() {
        assertEquals(ChannelPickerMatches(emptyList(), 0), ChannelPickerSearch.search(channels, "missing", null))
        assertEquals(ChannelPickerMatches(emptyList(), 0), ChannelPickerSearch.search(emptyList(), "", null))
    }

    @Test fun `obsolete huge search cooperatively stops without publishing partial matches`() {
        var visited = 0
        assertThrows(CancellationException::class.java) {
            ChannelPickerSearch.search(List(100_000) { channels[0] }, "missing", null) {
                if (++visited == 64) throw CancellationException()
            }
        }
        assertEquals(64, visited)
    }

    @Test fun `the player's picker matches by the same rule as the playlist search`() {
        val session = listOf(
            M3uChannel("HBO   Max", "https://example.test/hbo"),
            M3uChannel("Ch 7", "https://example.test/7", tvgName = "Discovery Channel"),
            M3uChannel("П\u2019ятий канал", "https://example.test/5"),
            M3uChannel("Sport\u00A0HD", "https://example.test/sport"),
        )
        val groups = listOf(GroupedChannels(ChannelGroup.Custom("All"), session))
        for (query in listOf("hbo max", "discovery", "п'ятий", "sport hd", "SPORT\u00A0HD", "missing")) {
            val playlist = (ChannelSearch.search(groups, query) as ChannelSearchOutcome.Matches)
                .results.map { session.indexOf(it.channel) }
            assertEquals("query=$query", playlist, ChannelPickerSearch.search(session, query, null).positions)
        }
    }
}
