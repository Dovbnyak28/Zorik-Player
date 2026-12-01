package app.zorik.player.core.cast

/** One stream a channel carries, as its PMT lists it. */
data class TsElementaryStream(val streamType: Int, val pid: Int)

private const val SYNC_BYTE = 0x47
private const val BYTE_MASK = 0xFF
private const val BYTE_SHIFT = 8

// Packet header.
private const val PID_OFFSET = 1
private const val PID_HIGH_MASK = 0x1F
private const val ADAPTATION_FIELD_CONTROL_OFFSET = 3
private const val ADAPTATION_FIELD_CONTROL_SHIFT = 4
private const val ADAPTATION_FIELD_CONTROL_MASK = 0x03
private const val ADAPTATION_ONLY = 0b10
private const val ADAPTATION_AND_PAYLOAD = 0b11
private const val PAYLOAD_ONLY = 0b01
private const val HEADER_SIZE = 4
private const val ADAPTATION_PAYLOAD_PREFIX_SIZE = 5

// Any PAT or PMT section.
private const val SECTION_LENGTH_OFFSET = 1
private const val SECTION_HEADER_SIZE = 3
private const val LENGTH_HIGH_MASK = 0x0F
private const val CRC_SIZE = 4

private const val PAT_TABLE_ID = 0x00
private const val PAT_PROGRAMS_OFFSET = 8
private const val PAT_PROGRAM_ENTRY_SIZE = 4
private const val PAT_PROGRAM_PID_OFFSET = 2

private const val PMT_TABLE_ID = 0x02
private const val PMT_PCR_PID_OFFSET = 8

// PCR_PID occupies section bytes 8-9, so the section must be at least 10 bytes to contain it.
private const val PMT_PCR_PID_END = 10
private const val PMT_PROGRAM_INFO_LENGTH_OFFSET = 10
private const val PMT_FIXED_HEADER_SIZE = 12
private const val PMT_ES_ENTRY_HEADER_SIZE = 5
private const val PMT_ES_PID_OFFSET = 1
private const val PMT_ES_INFO_LENGTH_OFFSET = 3

/**
 * Reads MPEG-TS packet headers, and the two tables that say what a channel carries: PAT names the
 * PMT's PID, and the PMT lists the streams.
 *
 * Shared by [TsProgramInfoParser], which classifies a probed prefix, and `proxy/TsSegmenter`, which
 * walks a live stream packet by packet. Each used to have its own copy, and all of it reads bytes
 * from someone else's server: a bounds check fixed in one copy would still be missing in the other.
 *
 * A packet is `data[offset, offset + PACKET_SIZE)`, so a caller can pass its read buffer without
 * copying packets out of it. The caller makes sure that range lies inside `data`; nothing here reads
 * past its end. Only tables that fit in one packet are read - true for virtually every real
 * broadcast. A truncated or malformed table reads as missing and never throws.
 */
object TsPacketReader {

    const val PACKET_SIZE = 188
    const val PAT_PID = 0x0000

    fun startsWithSyncByte(data: ByteArray, offset: Int): Boolean = byteAt(data, offset) == SYNC_BYTE

    fun pidOf(data: ByteArray, offset: Int): Int = pidAt(data, offset + PID_OFFSET)

    /** null if this packet carries no adaptation field at all (payload-only). */
    fun adaptationFieldLength(data: ByteArray, offset: Int): Int? =
        when (adaptationFieldControl(data, offset)) {
            ADAPTATION_ONLY, ADAPTATION_AND_PAYLOAD -> byteAt(data, offset + HEADER_SIZE)
            else -> null
        }

    /** The PMT's PID for the first real program, or null if this packet holds no readable PAT. */
    fun firstProgramPid(data: ByteArray, offset: Int): Int? =
        section(data, offset, PAT_TABLE_ID, minSize = 1)?.let(::firstProgramPid)

    /** Every stream the PMT lists, in its order; empty if this packet holds no readable PMT. */
    fun elementaryStreams(data: ByteArray, offset: Int): List<TsElementaryStream> =
        // Must fit the fixed header through program_info_length before any of it can be read.
        section(data, offset, PMT_TABLE_ID, PMT_FIXED_HEADER_SIZE)?.let(::elementaryStreams).orEmpty()

    /** The PMT's raw 13-bit PCR_PID, or null if this packet holds no readable PMT - which is not the
     * same as a PMT that declares it has no PCR (0x1FFF). */
    fun pcrPid(data: ByteArray, offset: Int): Int? =
        section(data, offset, PMT_TABLE_ID, PMT_PCR_PID_END)?.let { pidAt(it, PMT_PCR_PID_OFFSET) }

    /** The packet's payload past the adaptation field and pointer_field, if it is the [tableId] table
     * and has at least [minSize] bytes. A copy, but only PAT and PMT packets are ever read this far. */
    private fun section(data: ByteArray, offset: Int, tableId: Int, minSize: Int): ByteArray? {
        val packetEnd = offset + PACKET_SIZE
        val payloadStart = when (adaptationFieldControl(data, offset)) {
            ADAPTATION_AND_PAYLOAD -> offset + ADAPTATION_PAYLOAD_PREFIX_SIZE + byteAt(data, offset + HEADER_SIZE)
            PAYLOAD_ONLY -> offset + HEADER_SIZE
            else -> null
        }
        return payloadStart
            ?.takeIf { it < packetEnd }
            ?.let { start -> start + 1 + byteAt(data, start) }
            ?.takeIf { it < packetEnd }
            ?.let { data.copyOfRange(it, packetEnd) }
            ?.takeIf { it.size >= minSize && byteAt(it, 0) == tableId }
    }

    private fun firstProgramPid(section: ByteArray): Int? {
        val end = entriesEnd(section)
        // `cursor`, not `offset`: offsets index the 188-byte packet, this indexes the section cut out
        // of it. Mixing the two up would be an off-by-one against the wrong buffer.
        var cursor = PAT_PROGRAMS_OFFSET
        while (cursor + PAT_PROGRAM_ENTRY_SIZE <= end) {
            // Program number 0 is the network table, not a channel.
            if (uint16At(section, cursor) != 0) return pidAt(section, cursor + PAT_PROGRAM_PID_OFFSET)
            cursor += PAT_PROGRAM_ENTRY_SIZE
        }
        return null
    }

    private fun elementaryStreams(section: ByteArray): List<TsElementaryStream> {
        val end = entriesEnd(section)
        val streams = mutableListOf<TsElementaryStream>()
        var cursor = PMT_FIXED_HEADER_SIZE + lengthAt(section, PMT_PROGRAM_INFO_LENGTH_OFFSET)
        while (cursor + PMT_ES_ENTRY_HEADER_SIZE <= end) {
            streams += TsElementaryStream(byteAt(section, cursor), pidAt(section, cursor + PMT_ES_PID_OFFSET))
            cursor += PMT_ES_ENTRY_HEADER_SIZE + lengthAt(section, cursor + PMT_ES_INFO_LENGTH_OFFSET)
        }
        return streams
    }

    /** Where a table's entries stop: before its CRC, and never past the bytes that are really here,
     * whatever length the table claims. */
    private fun entriesEnd(section: ByteArray): Int {
        if (section.size < SECTION_HEADER_SIZE) return 0
        val declaredEnd = SECTION_HEADER_SIZE + lengthAt(section, SECTION_LENGTH_OFFSET) - CRC_SIZE
        return minOf(declaredEnd, section.size)
    }

    private fun adaptationFieldControl(data: ByteArray, offset: Int): Int =
        (data[offset + ADAPTATION_FIELD_CONTROL_OFFSET].toInt() shr ADAPTATION_FIELD_CONTROL_SHIFT) and
            ADAPTATION_FIELD_CONTROL_MASK

    private fun byteAt(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and BYTE_MASK

    private fun uint16At(bytes: ByteArray, index: Int): Int =
        (byteAt(bytes, index) shl BYTE_SHIFT) or byteAt(bytes, index + 1)

    /** A 13-bit PID: the low 5 bits of one byte, then the next byte. */
    private fun pidAt(bytes: ByteArray, index: Int): Int =
        ((byteAt(bytes, index) and PID_HIGH_MASK) shl BYTE_SHIFT) or byteAt(bytes, index + 1)

    /** A 12-bit length: the low 4 bits of one byte, then the next byte. */
    private fun lengthAt(bytes: ByteArray, index: Int): Int =
        ((byteAt(bytes, index) and LENGTH_HIGH_MASK) shl BYTE_SHIFT) or byteAt(bytes, index + 1)
}
