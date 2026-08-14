package dev.foksa.camerashareconverter.transcoder

import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HybridTranscoderRouteTest {
    @Test
    fun `422 input routes directly to native engine`() = runBlocking {
        val hardware = FakeEngine(canHandleInput = false, failureCode = FailureCode.ENGINE_ERROR)
        val native = FakeNative(succeeds = true)

        val outcome = HybridTranscoder(hardware, native).transcode(
            request(ChromaSampling.YUV422),
        ) {}

        assertTrue(outcome is TranscodeOutcome.Success)
        assertFalse(hardware.called)
        assertTrue(native.called)
    }

    @Test
    fun `hardware engine failure falls back to native engine`() = runBlocking {
        val hardware = FakeEngine(canHandleInput = true, failureCode = FailureCode.ENGINE_ERROR)
        val native = FakeNative(succeeds = true)

        val outcome = HybridTranscoder(hardware, native).transcode(request()) {}

        assertTrue(outcome is TranscodeOutcome.Success)
        assertTrue(hardware.called)
        assertTrue(native.called)
    }

    @Test
    fun `non recoverable hardware failure does not run native engine`() = runBlocking {
        val hardware = FakeEngine(canHandleInput = true, failureCode = FailureCode.INSUFFICIENT_STORAGE)
        val native = FakeNative(succeeds = true)

        val outcome = HybridTranscoder(hardware, native).transcode(request()) {}

        assertTrue(outcome is TranscodeOutcome.Failure)
        assertTrue(hardware.called)
        assertFalse(native.called)
    }

    private fun request(chroma: ChromaSampling = ChromaSampling.YUV420): TranscodeRequest {
        val probe = MediaProbe(
            codec = VideoCodec.HEVC,
            codecLabel = "HEVC",
            profileLabel = "Main 10",
            width = 3840,
            height = 2160,
            rotationDegrees = 0,
            frameRate = 50.0,
            durationMs = 1_000,
            bitDepth = 10,
            chromaSampling = chroma,
            transfer = TransferCharacteristic.BT709,
            encrypted = false,
            audioCodec = null,
            audioChannels = null,
            audioSampleRate = null,
            creationTimeEpochMs = null,
            sourceBitrate = null,
        )
        return TranscodeRequest("content://test/input", File("output.mp4"), probe, ExportSpec.forProbe(probe))
    }

    private open class FakeEngine(
        private val canHandleInput: Boolean,
        private val failureCode: FailureCode,
        private val succeeds: Boolean = false,
    ) : TranscodeEngine {
        override val name = "fake"
        var called = false

        override fun canHandle(probe: MediaProbe) = canHandleInput

        override suspend fun transcode(
            request: TranscodeRequest,
            onProgress: suspend (TranscodeProgress) -> Unit,
        ): TranscodeOutcome {
            called = true
            return if (succeeds) {
                TranscodeOutcome.Success(TranscodeResult(name, request.outputFile))
            } else {
                TranscodeOutcome.Failure(TranscodeFailure(failureCode, "failed"))
            }
        }

        override fun cancel() = Unit
    }

    private class FakeNative(succeeds: Boolean) :
        FakeEngine(canHandleInput = false, failureCode = FailureCode.ENGINE_ERROR, succeeds = succeeds),
        NativeMediaBridge {
        override val isAvailable = true
        override fun canHandle(probe: MediaProbe) = true
        override suspend fun probe(uri: Uri): MediaProbe? = null
    }
}
