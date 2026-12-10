package app.zorik.player.icons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class IconMemoryCacheKeyTest {
    @Test fun `identical channel IDs share a key`() {
        assertEquals(IconMemoryCacheKey.of("id"), IconMemoryCacheKey.of("id"))
    }

    @Test fun `different channel IDs never share a key`() {
        assertNotEquals(IconMemoryCacheKey.of("news"), IconMemoryCacheKey.of("sport"))
    }

    @Test fun `missing and blank IDs share the empty candidate result`() {
        assertEquals(IconMemoryCacheKey.of(null), IconMemoryCacheKey.of(" "))
    }

    @Test fun `different playlist logos never share a key`() {
        val first = IconMemoryCacheKey.of("news", "https://a.test/1.png")
        assertNotEquals(first, IconMemoryCacheKey.of("news", "https://a.test/2.png"))
        assertNotEquals(IconMemoryCacheKey.of("news"), IconMemoryCacheKey.of("news", "https://a.test/1.png"))
    }

    @Test fun `an ID and a logo cannot pass for another pair`() {
        assertNotEquals(IconMemoryCacheKey.of("ab", "https://c.test"), IconMemoryCacheKey.of("a", "bhttps://c.test"))
        assertNotEquals(IconMemoryCacheKey.of("2:abhttps://c.test"), IconMemoryCacheKey.of("ab", "https://c.test"))
    }

    @Test fun `literal null and delimiters are valid distinct IDs`() {
        assertNotEquals(IconMemoryCacheKey.of(null), IconMemoryCacheKey.of("null"))
        assertNotEquals(IconMemoryCacheKey.of("news|sport"), IconMemoryCacheKey.of("news"))
    }
}
