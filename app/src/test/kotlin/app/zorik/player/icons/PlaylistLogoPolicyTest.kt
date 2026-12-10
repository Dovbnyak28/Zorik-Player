package app.zorik.player.icons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistLogoPolicyTest {
    @Test fun `plain http and https logos are accepted as written`() {
        assertEquals("https://i.imgur.com/abc.png", PlaylistLogoPolicy.safeUrl("https://i.imgur.com/abc.png"))
        val withPortAndQuery = "http://logo.example:8080/a.png?w=200"
        assertEquals(withPortAndQuery, PlaylistLogoPolicy.safeUrl(withPortAndQuery))
        assertEquals("HTTPS://Logo.Example/a.png", PlaylistLogoPolicy.safeUrl("  HTTPS://Logo.Example/a.png "))
    }

    @Test fun `the fragment is dropped, as it never reaches the server`() {
        assertEquals("https://logo.example/a.png", PlaylistLogoPolicy.safeUrl("https://logo.example/a.png#v2"))
    }

    @Test fun `missing and blank logos are not URLs`() {
        assertNull(PlaylistLogoPolicy.safeUrl(null))
        assertNull(PlaylistLogoPolicy.safeUrl("   "))
        assertNull(PlaylistLogoPolicy.safeUrl("#only-a-fragment"))
    }

    @Test fun `local and script schemes are refused`() {
        for (raw in listOf(
            "file:///sdcard/logo.png",
            "content://media/external/images/1",
            "data:image/png;base64,iVBORw0KGgo=",
            "javascript:alert(1)",
            "ftp://logo.example/a.png",
            "//logo.example/a.png",
            "logos/a.png",
        )) {
            assertNull(raw, PlaylistLogoPolicy.safeUrl(raw))
        }
    }

    @Test fun `credentials in the address are refused`() {
        assertNull(PlaylistLogoPolicy.safeUrl("https://user:secret@logo.example/a.png"))
    }

    @Test fun `malformed, hostless and out of range addresses are refused`() {
        assertNull(PlaylistLogoPolicy.safeUrl("https://logo.example/a b.png"))
        assertNull(PlaylistLogoPolicy.safeUrl("https:///a.png"))
        assertNull(PlaylistLogoPolicy.safeUrl("https://logo.example:70000/a.png"))
    }

    @Test fun `an oversized address is refused`() {
        val long = "https://logo.example/" + "a".repeat(PlaylistLogoPolicy.MAX_URL_LENGTH)
        assertNull(PlaylistLogoPolicy.safeUrl(long))
    }
}
