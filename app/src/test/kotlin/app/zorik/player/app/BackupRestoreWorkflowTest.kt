package app.zorik.player.app

import android.net.Uri
import app.zorik.player.backup.BackupCodec
import app.zorik.player.backup.BackupData
import app.zorik.player.backup.BackupSettings
import app.zorik.player.core.security.BackupCipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

/** The encrypted case runs the production 600k-round PBKDF2 three times. Robolectric installs
 * Conscrypt as the first JCA provider by default, and its JNI HMAC makes each derivation ~10x
 * slower than the JVM's (about 1.4 s against 0.13 s), so a loaded machine pushed one past the 10 s
 * wait. Nothing here needs Conscrypt: AES-GCM and HMAC behave the same on the JVM's provider.
 * The waits that cover a derivation get their own bound, since a starved JIT still slows it. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BackupRestoreWorkflowTest {
    private val data = BackupData(emptyList(), emptyList(), BackupSettings(bufferSize = "LARGE"))
    private val uri = Uri.parse("content://test/backup")

    private suspend fun await(
        workflow: BackupRestoreWorkflow,
        timeoutMillis: Long = STATE_WAIT_MILLIS,
        accepts: (BackupRestoreState) -> Boolean,
    ) = withTimeout(timeoutMillis) { while (!accepts(workflow.state.value)) delay(5) }

    @Test fun previewAndCancelNeverWriteThenConfirmationWritesOnlyOnce() = runBlocking {
        var applied = 0
        val workflow = BackupRestoreWorkflow(
            this, { BackupCodec.encode(data).toByteArray() }, { it },
            { data.copy(settings = BackupSettings()) }, { launch { applied++ } },
        )
        workflow.open(uri)
        await(workflow) { it is BackupRestoreState.Preview }
        assertEquals(0, applied)
        workflow.cancel()
        workflow.confirm()
        assertEquals(0, applied)
        workflow.open(uri)
        await(workflow) { it is BackupRestoreState.Preview }
        workflow.confirm()
        workflow.confirm()
        await(workflow) { it == BackupRestoreState.Idle }
        assertEquals(1, applied)
    }

    @Test fun encryptedInputCannotMutateUntilPasswordAndConfirmation() = runBlocking {
        val password = "a sufficiently long password".toCharArray()
        val encrypted = BackupCipher.encrypt(BackupCodec.encode(data).toByteArray(), password)
        var applied = 0
        val workflow = BackupRestoreWorkflow(this, { encrypted }, { it }, { data }, { launch { applied++ } })
        workflow.open(uri)
        await(workflow) { it is BackupRestoreState.PasswordRequired }
        workflow.unlock("a different long password".toCharArray())
        await(workflow, KEY_DERIVATION_WAIT_MILLIS) { it == BackupRestoreState.PasswordRequired(failed = true) }
        assertEquals(0, applied)
        workflow.unlock(password)
        await(workflow, KEY_DERIVATION_WAIT_MILLIS) { it is BackupRestoreState.Preview }
        assertEquals(0, applied)
        workflow.confirm()
        await(workflow) { it == BackupRestoreState.Idle }
        assertEquals(1, applied)
    }

    @Test fun changedDeviceStateRequiresRefreshedPreviewBeforeApply() = runBlocking {
        var current = data.copy(settings = BackupSettings())
        var applied = 0
        val workflow = BackupRestoreWorkflow(
            this, { BackupCodec.encode(data).toByteArray() }, { it }, { current }, { launch { applied++ } },
        )
        workflow.open(uri)
        await(workflow) { it is BackupRestoreState.Preview }
        current = data
        workflow.confirm()
        await(workflow) { it is BackupRestoreState.Preview }
        assertEquals(0, applied)
        workflow.confirm()
        await(workflow) { it == BackupRestoreState.Idle }
        assertEquals(1, applied)
    }

    @Test fun replacedAndCancelledReadersCannotPublishAnOldPreview() = runBlocking {
        val gate = CompletableDeferred<ByteArray?>()
        var reads = 0
        val workflow = BackupRestoreWorkflow(
            this, { if (++reads == 1) gate.await() else BackupCodec.encode(data).toByteArray() },
            { it }, { data }, { launch {} },
        )
        workflow.open(uri)
        delay(10)
        workflow.open(uri)
        await(workflow) { it is BackupRestoreState.Preview }
        gate.complete("invalid".toByteArray())
        delay(10)
        assertTrue(workflow.state.value is BackupRestoreState.Preview)
        workflow.cancel()
    }

    @Test fun invalidPortablePayloadFailsWithoutApplying() = runBlocking {
        var applied = 0
        val workflow = BackupRestoreWorkflow(
            this, { BackupCodec.encode(data).toByteArray() }, { null }, { data }, { launch { applied++ } },
        )
        workflow.open(uri)
        await(workflow) { it == BackupRestoreState.Failed }
        workflow.confirm()
        assertEquals(0, applied)
    }

    private companion object {
        const val STATE_WAIT_MILLIS = 10_000L
        const val KEY_DERIVATION_WAIT_MILLIS = 60_000L
    }
}
