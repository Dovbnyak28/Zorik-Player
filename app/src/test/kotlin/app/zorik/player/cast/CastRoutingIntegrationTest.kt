package app.zorik.player.cast

import app.zorik.player.core.cast.CastCompatibilityVerdict
import app.zorik.player.core.cast.VideoCodec
import app.zorik.player.data.cast.ProxyRouteSelector
import app.zorik.player.data.cast.RESOURCE_TYPE_PLAYLIST
import app.zorik.player.data.cast.ResourceEntry
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

private const val PROGRAM_NUMBER = 1
private const val ORIGIN_URL = "https://origin.example/live"
private const val PMT_PID = 0x100
private const val VIDEO_PID = 0x101
private const val AUDIO_PID = 0x102

private fun tsPacket(pid: Int, section: ByteArray): ByteArray {
    val packet = ByteArray(188) { 0xFF.toByte() }
    packet[0] = 0x47.toByte()
    packet[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
    packet[2] = (pid and 0xFF).toByte()
    packet[3] = 0x10
    packet[4] = 0x00
    section.copyInto(packet, destinationOffset = 5)
    return packet
}

private fun buildPatSection(programNumber: Int, pmtPid: Int): ByteArray {
    val programLoop = byteArrayOf(
        (programNumber shr 8).toByte(), (programNumber and 0xFF).toByte(),
        (0xE0 or ((pmtPid shr 8) and 0x1F)).toByte(), (pmtPid and 0xFF).toByte(),
    )
    val sectionLength = 5 + programLoop.size + 4
    val header = byteArrayOf(
        0x00,
        (0xB0 or ((sectionLength shr 8) and 0x0F)).toByte(), (sectionLength and 0xFF).toByte(),
        0x00, 0x01,
        0xC1.toByte(),
        0x00,
        0x00,
    )
    return header + programLoop + ByteArray(4)
}

private fun buildPmtSection(programNumber: Int, pcrPid: Int, streams: List<Pair<Int, Int>>): ByteArray {
    val streamsBytes = streams.flatMap { (type, pid) ->
        listOf(
            type.toByte(),
            (0xE0 or ((pid shr 8) and 0x1F)).toByte(), (pid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
        )
    }.toByteArray()
    val programInfoLength = 0
    val sectionLength = 2 + 1 + 1 + 1 + 2 + 2 + programInfoLength + streamsBytes.size + 4
    val header = byteArrayOf(
        0x02,
        (0xB0 or ((sectionLength shr 8) and 0x0F)).toByte(), (sectionLength and 0xFF).toByte(),
        (programNumber shr 8).toByte(), (programNumber and 0xFF).toByte(),
        0xC1.toByte(),
        0x00,
        0x00,
        (0xE0 or ((pcrPid shr 8) and 0x1F)).toByte(), (pcrPid and 0xFF).toByte(),
        (0xF0 or ((programInfoLength shr 8) and 0x0F)).toByte(), (programInfoLength and 0xFF).toByte(),
    )
    return header + streamsBytes + ByteArray(4)
}

/** A minimal, realistic raw-TS byte prefix (PAT + PMT declaring the given elementary streams), as
 * a raw MPEG-TS origin starts its response, with no HLS playlist wrapping at all. */
private fun rawTsBytes(streams: List<Pair<Int, Int>>): ByteArray {
    val pat = tsPacket(0x0000, buildPatSection(PROGRAM_NUMBER, PMT_PID))
    val pmt = tsPacket(PMT_PID, buildPmtSection(PROGRAM_NUMBER, streams.first().second, streams))
    return pat + pmt
}

/**
 * The observe -> verdict -> route chain end to end, without any network I/O (see
 * docs/CAST_PLAYBACK_RULES.md's routing table): an origin response goes through
 * [ProxyRouteSelector], the same code that routes it in the proxy, and the observation that
 * publishes decides the Cast route.
 */
class CastRoutingIntegrationTest {

    private fun routeFor(body: ByteArray, contentType: String? = null): CastRouteDecision {
        val response = Response.Builder()
            .request(Request.Builder().url(ORIGIN_URL).build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .apply { contentType?.let { header("Content-Type", it) } }
            .body(body.toResponseBody())
            .build()
        val resource = ResourceEntry(
            type = RESOURCE_TYPE_PLAYLIST, originalUrl = ORIGIN_URL, userAgent = "Zorik Test", referrer = null,
        )
        val diagnostic = requireNotNull(ProxyRouteSelector.select(resource, response, remuxEnabled = true).diagnostic)
        return CastDeliveryStrategy.onDiagnosticResult(diagnostic.verdict, diagnostic.sourceKind)
    }

    @Test
    fun `raw TS with H264 and AAC routes straight to proxy remux`() {
        val bytes = rawTsBytes(listOf(0x1B to VIDEO_PID, 0x0F to AUDIO_PID))
        assertEquals(CastRouteDecision.ProxyImmediately, routeFor(bytes))
    }

    @Test
    fun `raw TS with MPEG-2 and MP2 is blocked with no proxy attempt`() {
        val bytes = rawTsBytes(listOf(0x02 to VIDEO_PID, 0x04 to AUDIO_PID))
        val expected = CastRouteDecision.Blocked(CastCompatibilityVerdict.IncompatibleVideo(VideoCodec.Mpeg2Video))
        assertEquals(expected, routeFor(bytes))
    }

    /** HLS codecs are never fetched separately - a second request can cut off a one-connection
     * account - so an HLS origin is Hls/Unknown, and direct-then-watchdog proceeds as normal. */
    @Test
    fun `HLS takes no route action - direct-then-watchdog proceeds as normal`() {
        val playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:6.0,\nsegment0.ts\n".toByteArray()

        assertEquals(CastRouteDecision.NoAction, routeFor(playlist))
    }
}
