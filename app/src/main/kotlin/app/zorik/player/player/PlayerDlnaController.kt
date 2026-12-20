package app.zorik.player.player

import app.zorik.player.dlna.DlnaDevice
import app.zorik.player.dlna.DlnaSessionRepository
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.playlist.streamRequest

/** User-initiated DLNA operations, separate from PlayerViewModel's Media3 wiring. */
class PlayerDlnaController(
    private val repository: DlnaSessionRepository,
    private val beforeConnect: () -> Unit = {},
    private val currentChannel: () -> M3uChannel?,
) {
    suspend fun discoverDevices(): List<DlnaDevice> = repository.discoverDevices()

    /** No-op with no channel loaded - there would be nothing to hand the renderer. */
    fun connect(device: DlnaDevice) {
        val channel = currentChannel() ?: return
        val request = channel.streamRequest()
        beforeConnect()
        repository.connect(
            device, request.url, channel.displayName, request.userAgent, request.referrer, channel.localVideo,
        )
    }

    fun stop() = repository.stop()

    /** A delayed UI gesture must still belong to the renderer shown when it began. */
    fun setVolume(device: DlnaDevice, volume: Int) = repository.setVolume(device, volume)
}
