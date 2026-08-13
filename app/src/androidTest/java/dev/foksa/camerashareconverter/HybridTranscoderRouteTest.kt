package dev.foksa.camerashareconverter

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.foksa.camerashareconverter.transcoder.ChromaSampling
import dev.foksa.camerashareconverter.transcoder.ExportSpec
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.HybridTranscoder
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import dev.foksa.camerashareconverter.transcoder.NativeMediaBridge
import dev.foksa.camerashareconverter.transcoder.TranscodeEngine
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.TranscodeOutcome
import dev.foksa.camerashareconverter.transcoder.TranscodeProgress
import dev.foksa.camerashareconverter.transcoder.TranscodeRequest
import dev.foksa.camerashareconverter.transcoder.TranscodeResult
import dev.foksa.camerashareconverter.transcoder.TransferCharacteristic
import dev.foksa.camerashareconverter.transcoder.VideoCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class HybridTranscoderRouteTest {
    @Test
    fun forceNativeRouteFor422Input() = runBlocking {
        val hardware = FakeEngine(canHandleInput = false, success = false)
        val native = FakeNative(success = true)

        val outcome = HybridTranscoder(hardware, native).transcode(
            request(ChromaSampling.YUV422),
        ) {}

        assertTrue(outcome is TranscodeOutcome.Success)
        assertFalse(hardware.called)
        assertTrue(native.called)
    }

    @Test
    fun hardwareFailureFallsBackToNativeRoute() = runBlocking {
        val hardware = FakeEngine(canHandleInput = true, success = false)
        val native = FakeNative(success = true)

        val outcome = HybridTranscoder(hardware, native).transcode(request()) {}

        assertTrue(outcome is TranscodeOutcome.Success)
        assertTrue(hardware.called)
        assertTrue(native.called)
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
        return TranscodeRequest(Uri.EMPTY, File("output.mp4"), probe, ExportSpec.forProbe(probe))
    }

    private open class FakeEngine(
        private val canHandleInput: Boolean,
        private val success: Boolean,
    ) : TranscodeEngine {
        override val name = "fake"
        var called = false
        override fun canHandle(probe: MediaProbe) = canHandleInput
        override suspend fun transcode(
            request: TranscodeRequest,
            onProgress: suspend (TranscodeProgress) -> Unit,
        ): TranscodeOutcome {
            called = true
            return if (success) {
                TranscodeOutcome.Success(TranscodeResult(name, request.outputFile))
            } else {
                TranscodeOutcome.Failure(TranscodeFailure(FailureCode.ENGINE_ERROR, "failed"))
            }
        }
        override fun cancel() = Unit
    }

    private class FakeNative(success: Boolean) : FakeEngine(false, success), NativeMediaBridge {
        override val isAvailable = true
        override fun canHandle(probe: MediaProbe) = true
        override suspend fun probe(uri: Uri): MediaProbe? = null
    }
}
