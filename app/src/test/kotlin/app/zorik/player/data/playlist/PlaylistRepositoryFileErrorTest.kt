package app.zorik.player.data.playlist

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.FileNotFoundException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A picked file that can no longer be read is reported as exactly that.
 *
 * It used to come out as the network error - "the phone never reached the server", in Help's words -
 * for a file that had been moved, deleted or whose read permission had expired. Nobody was going to
 * find that problem by checking their Wi-Fi.
 */
@RunWith(RobolectricTestRunner::class)
class PlaylistRepositoryFileErrorTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val uri: Uri = Uri.parse("content://com.example.documents/tree/playlist.m3u")

    @Test
    fun aFileThatCannotBeReadIsAFileErrorNotANetworkError() = runTest {
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            throw FileNotFoundException("No such file or directory")
        }

        val outcome = PlaylistRepository(context).loadFromFile(uri)

        assertEquals(PlaylistOutcome.FileUnreadable, outcome)
    }
}
