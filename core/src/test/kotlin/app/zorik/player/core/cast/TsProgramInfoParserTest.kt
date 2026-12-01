package app.zorik.player.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PROGRAM_NUMBER = 1
private const val PMT_PID = 0x100
private const val VIDEO_PID = 0x101
private const val AUDIO_PID = 0x102

private fun buildStream(streams: List<Pair<Int, Int>>): ByteArray {
    val pat = tsPacket(0x0000, buildPatSection(PROGRAM_NUMBER, PMT_PID))
    val pmt = tsPacket(PMT_PID, buildPmtSection(PROGRAM_NUMBER, streams.first().second, streams))
    return pat + pmt
}

/** Builds a single 188-byte packet whose section (after the payload-only adaptation field and
 * pointer_field are skipped) is exactly [sectionSize] bytes, with [tableId] as its first byte (if
 * any bytes exist at all) and everything else zeroed - a stand-in for a PAT/PMT table cut short
 * mid-broadcast, to probe every section-size boundary the parser's bounds checks care about. */
private fun truncatedSectionPacket(pid: Int, tableId: Int, sectionSize: Int): ByteArray {
    val packet = ByteArray(188)
    packet[0] = 0x47.toByte()
    packet[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
    packet[2] = (pid and 0xFF).toByte()
    packet[3] = 0x10 // payload-only, no adaptation field
    val pointerField = (183 - sectionSize).coerceIn(0, 255)
    packet[4] = pointerField.toByte()
    val sectionStart = 5 + pointerField
    if (sectionSize > 0 && sectionStart < 188) packet[sectionStart] = tableId.toByte()
    return packet
}

private val TRUNCATED_SECTION_SIZES = listOf(0, 1, 5, 11, 12, 13)

class TsProgramInfoParserTest {

    @Test
    fun `detects H264 video and AAC audio`() {
        val bytes = buildStream(listOf(0x1B to VIDEO_PID, 0x0F to AUDIO_PID))
        val info = TsProgramInfoParser.parse(bytes)
        assertEquals(VideoCodec.H264, info?.videoCodec)
        assertEquals(listOf(AudioCodec.Aac), info?.audioCodecs)
    }

    @Test
    fun `detects H264 video and MP2 audio`() {
        val bytes = buildStream(listOf(0x1B to VIDEO_PID, 0x04 to AUDIO_PID))
        val info = TsProgramInfoParser.parse(bytes)
        assertEquals(VideoCodec.H264, info?.videoCodec)
        assertEquals(listOf(AudioCodec.MpegAudio), info?.audioCodecs)
    }

    @Test
    fun `detects HEVC video and AC-3 audio`() {
        val bytes = buildStream(listOf(0x24 to VIDEO_PID, 0x81 to AUDIO_PID))
        val info = TsProgramInfoParser.parse(bytes)
        assertEquals(VideoCodec.Hevc, info?.videoCodec)
        assertEquals(listOf(AudioCodec.Ac3), info?.audioCodecs)
    }

    @Test
    fun `collects every audio track, not just the first`() {
        val bytes = buildStream(listOf(0x1B to VIDEO_PID, 0x0F to AUDIO_PID, 0x81 to AUDIO_PID + 1))
        val info = TsProgramInfoParser.parse(bytes)
        assertEquals(listOf(AudioCodec.Aac, AudioCodec.Ac3), info?.audioCodecs)
    }

    @Test
    fun `unrecognized but AV-range stream types map to Unknown with their code`() {
        val bytes = buildStream(listOf(0x20 to VIDEO_PID, 0x8A to AUDIO_PID))
        val info = TsProgramInfoParser.parse(bytes)
        assertEquals(VideoCodec.Unknown(0x20), info?.videoCodec)
        assertEquals(listOf(AudioCodec.Unknown(0x8A)), info?.audioCodecs)
    }

    @Test
    fun `returns null for data with no sync byte`() {
        assertNull(TsProgramInfoParser.parse(ByteArray(500)))
    }

    @Test
    fun `returns null for a stream with no PAT`() {
        val pmtOnly = tsPacket(PMT_PID, buildPmtSection(PROGRAM_NUMBER, VIDEO_PID, listOf(0x1B to VIDEO_PID)))
        assertNull(TsProgramInfoParser.parse(pmtOnly))
    }

    @Test
    fun `returns null for too short input`() {
        assertNull(TsProgramInfoParser.parse(ByteArray(10)))
    }

    @Test
    fun `truncated PAT sections at every size boundary never throw and yield null`() {
        for (size in TRUNCATED_SECTION_SIZES) {
            val pat = truncatedSectionPacket(0x0000, tableId = 0x00, sectionSize = size)
            assertNull(TsProgramInfoParser.parse(pat))
        }
    }

    @Test
    fun `truncated PMT sections at every size boundary never throw and yield null`() {
        for (size in TRUNCATED_SECTION_SIZES) {
            val pat = tsPacket(0x0000, buildPatSection(PROGRAM_NUMBER, PMT_PID))
            val pmt = truncatedSectionPacket(PMT_PID, tableId = 0x02, sectionSize = size)
            assertNull(TsProgramInfoParser.parse(pat + pmt))
        }
    }

    @Test
    fun `ignores unrelated PIDs when scanning for PAT and PMT`() {
        val noise = tsPacket(0x1FFF, ByteArray(180))
        val bytes = noise + buildStream(listOf(0x1B to VIDEO_PID, 0x0F to AUDIO_PID))
        val info = TsProgramInfoParser.parse(bytes)
        assertEquals(VideoCodec.H264, info?.videoCodec)
        assertTrue(info?.audioCodecs == listOf(AudioCodec.Aac))
    }
}
