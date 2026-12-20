package app.zorik.player.playlist

import app.zorik.player.favorites.FavoriteKey
import org.junit.Assert.assertEquals
import org.junit.Test

/** Kodi playlists append request headers to the address: `http://…/stream|User-Agent=…&Referer=…`. */
class StreamRequestTest {

    private fun request(
        streamUrl: String,
        userAgent: String? = null,
        referrer: String? = null,
    ): StreamRequest = M3uChannel("News", streamUrl, userAgent = userAgent, referrer = referrer).streamRequest()

    @Test
    fun `a plain address is requested as written, with the channel's own headers`() {
        assertEquals(
            StreamRequest("http://x/live.m3u8?a=1&b=2", "Agent", "https://site/"),
            request("http://x/live.m3u8?a=1&b=2", "Agent", "https://site/"),
        )
    }

    @Test
    fun `headers after the pipe leave the address and are sent`() {
        assertEquals(
            StreamRequest("http://x/live.m3u8?token=a", "Agent/1.0", "https://site/"),
            request("http://x/live.m3u8?token=a|User-Agent=Agent/1.0&Referer=https://site/"),
        )
    }

    @Test
    fun `encoded values are decoded the way Kodi does`() {
        assertEquals(
            StreamRequest("http://x/live", "Mozilla/5.0 (X11; Linux)", "https://site/?a=1&b=2"),
            request(
                "http://x/live|User-Agent=Mozilla%2F5.0+%28X11%3B%20Linux%29" +
                    "&Referer=https%3A%2F%2Fsite%2F%3Fa%3D1%26b%3D2",
            ),
        )
    }

    @Test
    fun `values written without encoding are taken as they are`() {
        assertEquals(
            StreamRequest("http://x/live", "Mozilla/5.0 (X11; Linux) 100% real", null),
            request("http://x/live|User-Agent=Mozilla/5.0 (X11; Linux) 100% real"),
        )
    }

    @Test
    fun `header names are matched in any case, with either spelling of referrer`() {
        assertEquals(
            StreamRequest("http://x/live", "Agent", "https://site/"),
            request("http://x/live |user-agent=Agent&REFERRER=https://site/"),
        )
    }

    @Test
    fun `a header after the pipe replaces only the same header from the playlist's own line`() {
        assertEquals(
            StreamRequest("http://x/live", "FromAddress", "https://from-line/"),
            request("http://x/live|User-Agent=FromAddress", "FromLine", "https://from-line/"),
        )
    }

    @Test
    fun `options the player cannot send still leave the address`() {
        listOf(
            "verifypeer=false", "Origin=https://site", "Cookie=a=b", "Authorization=Basic%20x",
            "X-Forwarded-For=1.2.3.4",
        ).forEach { option ->
            assertEquals(option, StreamRequest("http://x/live", null, null), request("http://x/live|$option"))
            assertEquals(
                option,
                StreamRequest("http://x/live", "Agent", null),
                request("http://x/live|$option&User-Agent=Agent"),
            )
        }
    }

    @Test
    fun `a pipe that belongs to the address stays in it`() {
        listOf(
            "http://x/live?sign=a|b", "http://x/live?sign=a|b=c", "http://x/live|", "http://x/a|b/live.ts",
        ).forEach { url -> assertEquals(StreamRequest(url, "Agent", null), request(url, "Agent")) }
        assertEquals(
            StreamRequest("http://x/live?sign=a|b", "Agent", null),
            request("http://x/live?sign=a|b|User-Agent=Agent"),
        )
    }

    @Test
    fun `a header value cannot smuggle in another header`() {
        assertEquals(
            StreamRequest("http://x/live", "FromLine", null),
            request("http://x/live|User-Agent=Agent%0D%0AX-Injected:%201&Referer=%D0%B0", "FromLine"),
        )
    }

    /**
     * Favorites, channel locks and "continue watching" are keyed by the address as the playlist
     * writes it. Cutting the headers off in the parser would have silently unlocked such a channel
     * and dropped it from favorites on the next refresh.
     */
    @Test
    fun `the channel keeps the address and key it had before headers were understood`() {
        val written = "http://x/live|User-Agent=Agent"
        val parsed = M3uParser.parse("#EXTM3U\n#EXTINF:-1,News\n$written").channels.single()
        assertEquals(written, parsed.streamUrl)
        assertEquals(FavoriteKey.of(M3uChannel("News", written)), FavoriteKey.of(parsed))
    }
}
