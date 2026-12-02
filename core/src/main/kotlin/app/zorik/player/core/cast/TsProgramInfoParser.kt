package app.zorik.player.core.cast

/** A single elementary stream's codec, as declared by its MPEG-TS PMT stream_type - not verified
 * against the actual bitstream, since this reads the stream's tables, not its frames. */
sealed interface VideoCodec {
    data object H264 : VideoCodec
    data object Hevc : VideoCodec
    data object Mpeg2Video : VideoCodec
    data class Unknown(val streamType: Int) : VideoCodec
}

sealed interface AudioCodec {
    data object Aac : AudioCodec
    data object AacLatm : AudioCodec

    /** PMT stream_type 0x03/0x04 ("MPEG-1/2 audio") doesn't distinguish MP2 from MP3 - both use
     * the same stream_type, and telling them apart needs an actual bitstream parse, not a PMT
     * read. Chromecast's Default Receiver officially plays MP3, and real receivers overwhelmingly
     * play MP2 too, so this is never treated as a hard incompatibility (see
     * [CastCompatibilityPolicy]) - only named in a post-failure message if casting doesn't pan out. */
    data object MpegAudio : AudioCodec
    data object Ac3 : AudioCodec
    data object Eac3 : AudioCodec
    data class Unknown(val streamType: Int) : AudioCodec
}

/** [videoCodec] is the first video-category elementary stream found (a program has at most one in
 * practice); [audioCodecs] lists every audio-category elementary stream (IPTV feeds commonly carry
 * more than one language/format track). */
data class TsProgramInfo(val videoCodec: VideoCodec?, val audioCodecs: List<AudioCodec>)

private const val STREAM_TYPE_MPEG1_VIDEO = 0x01
private const val STREAM_TYPE_MPEG2_VIDEO = 0x02
private const val STREAM_TYPE_MPEG1_AUDIO = 0x03
private const val STREAM_TYPE_MPEG2_AUDIO = 0x04
private const val STREAM_TYPE_PRIVATE_DATA = 0x06
private const val STREAM_TYPE_AAC = 0x0F
private const val STREAM_TYPE_MPEG4_VIDEO = 0x10
private const val STREAM_TYPE_AAC_LATM = 0x11
private const val STREAM_TYPE_H264 = 0x1B
private const val STREAM_TYPE_MPEG4_AUDIO = 0x1C
private const val STREAM_TYPE_MVC = 0x20
private const val STREAM_TYPE_HEVC = 0x24
private const val STREAM_TYPE_AVS = 0x42
private const val STREAM_TYPE_AC3 = 0x81
private const val STREAM_TYPE_PRIVATE_82 = 0x82
private const val STREAM_TYPE_PRIVATE_83 = 0x83
private const val STREAM_TYPE_PRIVATE_84 = 0x84
private const val STREAM_TYPE_PRIVATE_85 = 0x85
private const val STREAM_TYPE_PRIVATE_86 = 0x86
private const val STREAM_TYPE_EAC3 = 0x87
private const val STREAM_TYPE_DTS = 0x8A

/**
 * Walks PAT -> PMT (see [TsPacketReader]) to find every elementary stream's declared codec, for
 * [CastCompatibilityPolicy]'s verdict on a probed stream and so for the proxy's decision whether
 * to remux raw TS into HLS. A stream whose tables don't fit in one packet (or are missing from
 * the probed prefix) yields null rather than a crash, and callers treat that the same as
 * "couldn't determine the codecs".
 */
object TsProgramInfoParser {

    fun parse(bytes: ByteArray): TsProgramInfo? {
        val packets = packetOffsets(bytes)
        val pmtPid = packets.firstNotNullOfOrNull { packet ->
            if (TsPacketReader.pidOf(bytes, packet) == TsPacketReader.PAT_PID) {
                TsPacketReader.firstProgramPid(bytes, packet)
            } else {
                null
            }
        }
        val streamTypes = pmtPid
            ?.let { expectedPid -> packets.firstOrNull { TsPacketReader.pidOf(bytes, it) == expectedPid } }
            ?.let { packet -> TsPacketReader.elementaryStreams(bytes, packet).map { it.streamType } }
        return streamTypes?.takeIf { it.isNotEmpty() }?.let(::programInfoFor)
    }

    /** Whether a PMT stream_type is a video one, including types this app has no codec name for. */
    fun isVideo(streamType: Int): Boolean = streamType in VIDEO_STREAM_TYPES

    private fun programInfoFor(streamTypes: List<Int>): TsProgramInfo {
        var videoCodec: VideoCodec? = null
        val audioCodecs = mutableListOf<AudioCodec>()
        for (streamType in streamTypes) {
            when (categoryOf(streamType)) {
                StreamCategory.VIDEO -> if (videoCodec == null) videoCodec = videoCodecFor(streamType)
                StreamCategory.AUDIO -> audioCodecs += audioCodecFor(streamType)
                StreamCategory.OTHER -> Unit
            }
        }
        return TsProgramInfo(videoCodec, audioCodecs)
    }

    /** Where each whole packet starts, scanning forward byte by byte to resync where it must. */
    private fun packetOffsets(bytes: ByteArray): List<Int> {
        val offsets = mutableListOf<Int>()
        var offset = 0
        while (offset + TsPacketReader.PACKET_SIZE <= bytes.size) {
            if (TsPacketReader.startsWithSyncByte(bytes, offset)) {
                offsets += offset
                offset += TsPacketReader.PACKET_SIZE
            } else {
                offset++
            }
        }
        return offsets
    }

    private enum class StreamCategory { VIDEO, AUDIO, OTHER }

    // A handful of additional real-world video/audio stream_types beyond the ones this app can
    // actually name a codec for, so those still route to Unknown(code) instead of being dropped
    // as OTHER (which is reserved for genuinely non-AV streams: subtitles, private data, etc.).
    private val VIDEO_STREAM_TYPES = setOf(
        STREAM_TYPE_MPEG1_VIDEO,
        STREAM_TYPE_MPEG2_VIDEO,
        STREAM_TYPE_MPEG4_VIDEO,
        STREAM_TYPE_H264,
        STREAM_TYPE_MVC,
        STREAM_TYPE_HEVC,
        STREAM_TYPE_AVS,
    )
    private val AUDIO_STREAM_TYPES = setOf(
        STREAM_TYPE_MPEG1_AUDIO,
        STREAM_TYPE_MPEG2_AUDIO,
        STREAM_TYPE_PRIVATE_DATA,
        STREAM_TYPE_AAC,
        STREAM_TYPE_AAC_LATM,
        STREAM_TYPE_MPEG4_AUDIO,
        STREAM_TYPE_AC3,
        STREAM_TYPE_PRIVATE_82,
        STREAM_TYPE_PRIVATE_83,
        STREAM_TYPE_PRIVATE_84,
        STREAM_TYPE_PRIVATE_85,
        STREAM_TYPE_PRIVATE_86,
        STREAM_TYPE_EAC3,
        STREAM_TYPE_DTS,
    )

    private fun categoryOf(streamType: Int): StreamCategory = when {
        isVideo(streamType) -> StreamCategory.VIDEO
        streamType in AUDIO_STREAM_TYPES -> StreamCategory.AUDIO
        else -> StreamCategory.OTHER
    }

    private fun videoCodecFor(streamType: Int): VideoCodec = when (streamType) {
        STREAM_TYPE_MPEG1_VIDEO, STREAM_TYPE_MPEG2_VIDEO -> VideoCodec.Mpeg2Video
        STREAM_TYPE_H264 -> VideoCodec.H264
        STREAM_TYPE_HEVC -> VideoCodec.Hevc
        else -> VideoCodec.Unknown(streamType)
    }

    private fun audioCodecFor(streamType: Int): AudioCodec = when (streamType) {
        STREAM_TYPE_MPEG1_AUDIO, STREAM_TYPE_MPEG2_AUDIO -> AudioCodec.MpegAudio
        STREAM_TYPE_AAC -> AudioCodec.Aac
        STREAM_TYPE_AAC_LATM -> AudioCodec.AacLatm
        STREAM_TYPE_AC3 -> AudioCodec.Ac3
        STREAM_TYPE_EAC3 -> AudioCodec.Eac3
        else -> AudioCodec.Unknown(streamType)
    }
}
