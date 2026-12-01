package app.zorik.player.core.cast

/* Hand-built MPEG-TS packets and tables, shared by the tests that read them. */

internal fun tsPacket(pid: Int, section: ByteArray): ByteArray {
    val packet = ByteArray(188) { 0xFF.toByte() }
    packet[0] = 0x47.toByte()
    packet[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
    packet[2] = (pid and 0xFF).toByte()
    packet[3] = 0x10
    packet[4] = 0x00
    section.copyInto(packet, destinationOffset = 5)
    return packet
}

internal fun buildPatSection(programNumber: Int, pmtPid: Int): ByteArray {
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

internal fun buildPmtSection(programNumber: Int, pcrPid: Int, streams: List<Pair<Int, Int>>): ByteArray {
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
