package app.zorik.player.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PACKET = TsPacketReader.PACKET_SIZE
private const val PMT_PID = 0x1ABC
private const val VIDEO_PID = 0x101
private const val AUDIO_PID = 0x102
private const val H264 = 0x1B
private const val AAC = 0x0F

private val STREAMS = listOf(H264 to VIDEO_PID, AAC to AUDIO_PID)

/**
 * The live remux hands over its read buffer with an offset, so every reader has to work inside one
 * packet of a larger array and stop at that packet's end.
 */
class TsPacketReaderTest {

    @Test
    fun `reads headers and tables of a packet in the middle of a buffer`() {
        val before = ByteArray(PACKET) { 0x55 }
        val pat = tsPacket(TsPacketReader.PAT_PID, buildPatSection(programNumber = 1, pmtPid = PMT_PID))
        val pmt = tsPacket(PMT_PID, buildPmtSection(programNumber = 1, pcrPid = VIDEO_PID, streams = STREAMS))
        val buffer = before + pat + pmt

        assertFalse(TsPacketReader.startsWithSyncByte(buffer, 0))
        assertTrue(TsPacketReader.startsWithSyncByte(buffer, PACKET))
        assertEquals(TsPacketReader.PAT_PID, TsPacketReader.pidOf(buffer, PACKET))
        assertEquals(PMT_PID, TsPacketReader.pidOf(buffer, 2 * PACKET))
        assertEquals(PMT_PID, TsPacketReader.firstProgramPid(buffer, PACKET))
        assertEquals(VIDEO_PID, TsPacketReader.pcrPid(buffer, 2 * PACKET))
        assertEquals(
            STREAMS.map { (type, pid) -> TsElementaryStream(type, pid) },
            TsPacketReader.elementaryStreams(buffer, 2 * PACKET),
        )
    }

    /** Both packets hold stream entries, and the table claims to be long enough to cover them all. */
    @Test
    fun `a table that claims to be longer than its packet stops at the packet's end`() {
        val many = List(40) { index -> H264 to index + 1 }
        val section = buildPmtSection(programNumber = 1, pcrPid = VIDEO_PID, streams = many)
        val roomInPacket = PACKET - 5
        val first = tsPacket(PMT_PID, section.copyOf(roomInPacket))
        val next = section.copyOfRange(roomInPacket, section.size).copyOf(PACKET)

        val alone = TsPacketReader.elementaryStreams(first, 0)

        assertEquals((1..34).toList(), alone.map { it.pid })
        assertEquals(alone, TsPacketReader.elementaryStreams(first + next, 0))
    }

    /** This PAT lists only the network table, so the bytes after that entry are its checksum. */
    @Test
    fun `a table's checksum is not read as one more entry`() {
        val section = buildPatSection(programNumber = 0, pmtPid = 0x10)
        section.fill(element = 0x11, fromIndex = section.size - 4)

        assertNull(TsPacketReader.firstProgramPid(tsPacket(TsPacketReader.PAT_PID, section), 0))
    }

    /** PCR_PID ends at byte 10 of the table, and the streams start after byte 12. */
    @Test
    fun `a table cut off after ten bytes still gives its PCR PID but no streams`() {
        val section = buildPmtSection(programNumber = 1, pcrPid = VIDEO_PID, streams = STREAMS)
        val packet = tsPacket(PMT_PID, ByteArray(0))
        val start = PACKET - 10
        packet[4] = (start - 5).toByte()
        section.copyInto(packet, start, endIndex = 10)

        assertEquals(VIDEO_PID, TsPacketReader.pcrPid(packet, 0))
        assertEquals(emptyList<TsElementaryStream>(), TsPacketReader.elementaryStreams(packet, 0))
    }

    @Test
    fun `skips an adaptation field in front of the table`() {
        val section = buildPatSection(programNumber = 1, pmtPid = PMT_PID)
        val adaptationLength = 7
        val packet = tsPacket(TsPacketReader.PAT_PID, ByteArray(0))
        packet[3] = 0x30 // adaptation field, then payload
        packet[4] = adaptationLength.toByte()
        val pointerField = 5 + adaptationLength
        packet[pointerField] = 0
        section.copyInto(packet, pointerField + 1)

        assertEquals(adaptationLength, TsPacketReader.adaptationFieldLength(packet, 0))
        assertEquals(PMT_PID, TsPacketReader.firstProgramPid(packet, 0))
    }

    @Test
    fun `a packet without payload has no tables`() {
        val packet = tsPacket(PMT_PID, buildPmtSection(programNumber = 1, pcrPid = VIDEO_PID, streams = STREAMS))
        packet[3] = 0x20 // adaptation field only

        assertNull(TsPacketReader.firstProgramPid(packet, 0))
        assertNull(TsPacketReader.pcrPid(packet, 0))
        assertEquals(emptyList<TsElementaryStream>(), TsPacketReader.elementaryStreams(packet, 0))
    }

    @Test
    fun `a packet with payload only has no adaptation field`() {
        assertNull(TsPacketReader.adaptationFieldLength(tsPacket(PMT_PID, ByteArray(0)), 0))
    }
}
