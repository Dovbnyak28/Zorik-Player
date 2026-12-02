package app.zorik.player.proxy

import app.zorik.player.core.cast.TsPacketReader

/**
 * Sniffs whether a byte prefix looks like raw MPEG-TS: two sync bytes exactly one packet (188
 * bytes) apart is enough to rule out a coincidental single 0x47 byte in unrelated content, while
 * staying cheap enough to run on every probed response. Both sync bytes are always required, so a
 * response too short to contain the start of a second packet cannot qualify. Diagnostic/remux
 * callers inspect a larger prefix for codec data; MIME correction needs only these two packets.
 * A single leading 0x47
 * alone must never qualify: 0x47 is ASCII 'G', so a short plain-text upstream error served with
 * a 200 ("Gateway Time-out...") would otherwise classify as TS and spin up a pointless remux
 * session on garbage. Every check in the app uses this one, so they all agree on what "looks like
 * TS" means.
 */
object MpegTsSniffer {

    fun looksLikeMpegTs(bytes: ByteArray): Boolean = looksLikeMpegTs(bytes, bytes.size)

    /** Same probe for a populated prefix of a reusable buffer. Keeping [length] explicit avoids
     * copying a 64 KiB streaming buffer merely to inspect the first two packet boundaries. */
    fun looksLikeMpegTs(bytes: ByteArray, length: Int): Boolean {
        val available = length.coerceIn(0, bytes.size)
        return available > TsPacketReader.PACKET_SIZE &&
            TsPacketReader.startsWithSyncByte(bytes, 0) &&
            TsPacketReader.startsWithSyncByte(bytes, TsPacketReader.PACKET_SIZE)
    }
}
