package dev.foksa.cameravideoconverter.transcoder

import android.content.Context
import android.media.MediaCodecInfo
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

@androidx.annotation.OptIn(UnstableApi::class)
class Media3TranscodeEngine(private val context: Context) : TranscodeEngine {
    override val name: String = "Android hardware"

    @Volatile
    private var transformer: Transformer? = null
    private var activeContinuation: CancellableContinuation<TranscodeOutcome>? = null
    private var activeOutput: java.io.File? = null

    override fun canHandle(probe: MediaProbe): Boolean =
        probe.rejectionReason == null &&
            probe.codec in setOf(VideoCodec.H264, VideoCodec.HEVC) &&
            probe.chromaSampling !in setOf(ChromaSampling.YUV422, ChromaSampling.YUV444) &&
            (probe.bitDepth == null || probe.bitDepth <= 10)

    override suspend fun transcode(
        request: TranscodeRequest,
        onProgress: suspend (TranscodeProgress) -> Unit,
    ): TranscodeOutcome = withContext(Dispatchers.Main.immediate) {
        request.outputFile.parentFile?.mkdirs()
        request.outputFile.delete()
        try {
            coroutineScope {
                val progress = Channel<TranscodeProgress>(Channel.CONFLATED)
                val collector = launch {
                    for (update in progress) onProgress(update)
                }
                try {
                    suspendCancellableCoroutine<TranscodeOutcome> { continuation ->
                        startTransformer(request, { progress.trySend(it) }, continuation)
                    }
                } finally {
                    progress.close()
                    collector.join()
                }
            }
        } catch (cancellation: CancellationException) {
            request.outputFile.delete()
            throw cancellation
        } catch (error: Throwable) {
            request.outputFile.delete()
            TranscodeOutcome.Failure(
                TranscodeFailure(
                    FailureCode.ENGINE_ERROR,
                    "Android's hardware converter could not update or complete this conversion.",
                    "${error::class.java.simpleName}: ${error.message.orEmpty()}".takeLast(MAX_ERROR_DETAIL_LENGTH),
                ),
            )
        }
    }

    private fun startTransformer(
        request: TranscodeRequest,
        onProgress: (TranscodeProgress) -> Unit,
        continuation: CancellableContinuation<TranscodeOutcome>,
    ) {
        val handler = Handler(Looper.getMainLooper())
        val settings = VideoEncoderSettings.Builder()
            .setBitrate(request.spec.videoBitrate)
            .setiFrameIntervalSeconds(1f)
            .build()
        val audioSettings = AudioEncoderSettings.Builder()
            .setProfile(MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            .setBitrate(request.spec.audioBitrate)
            .build()
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setEnableFallback(true)
            .setRequestedVideoEncoderSettings(settings)
            .setRequestedAudioEncoderSettings(audioSettings)
            .build()
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, result: ExportResult) {
                clearActive()
                if (continuation.isActive) {
                    continuation.resume(
                        TranscodeOutcome.Success(TranscodeResult(name, request.outputFile)),
                    )
                }
            }

            override fun onError(
                composition: Composition,
                result: ExportResult,
                exception: ExportException,
            ) {
                clearActive()
                request.outputFile.delete()
                if (continuation.isActive) {
                    continuation.resume(
                        TranscodeOutcome.Failure(
                            TranscodeFailure(
                                FailureCode.ENGINE_ERROR,
                                "Android's hardware video converter could not process this clip.",
                                exception.message,
                            ),
                        ),
                    )
                }
            }
        }
        val created = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoderFactory)
            .setUsePlatformDiagnostics(false)
            .addListener(listener)
            .build()
        transformer = created
        activeContinuation = continuation
        activeOutput = request.outputFile

        val videoEffects = mutableListOf<Effect>()
        if (request.probe.displayWidth > request.spec.width || request.probe.displayHeight > request.spec.height) {
            videoEffects += Presentation.createForHeight(request.spec.height)
        }
        if (request.probe.frameRate > request.spec.frameRate + 0.5) {
            videoEffects += FrameDropEffect.createSimpleFrameDropEffect(
                request.probe.frameRate.toFloat(),
                request.spec.frameRate.toFloat(),
            )
        }
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(request.inputUri))
            .setEffects(Effects(audioProcessors(request), videoEffects))
            .build()

        val progressHolder = ProgressHolder()
        var lastPercent = -1
        val poll = object : Runnable {
            override fun run() {
                val active = transformer ?: return
                val state = active.getProgress(progressHolder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    val percent = progressHolder.progress.coerceIn(0, 99)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        onProgress(TranscodeProgress(percent))
                    }
                }
                if (transformer != null) handler.postDelayed(this, 500)
            }
        }
        continuation.invokeOnCancellation {
            handler.post {
                created.cancel()
                clearActive()
                request.outputFile.delete()
            }
        }
        created.start(edited, request.outputFile.absolutePath)
        handler.post(poll)
    }

    override fun cancel() {
        Handler(Looper.getMainLooper()).post {
            val active = transformer ?: return@post
            active.cancel()
            activeOutput?.delete()
            transformer = null
            activeOutput = null
            activeContinuation?.let { continuation ->
                activeContinuation = null
                if (continuation.isActive) {
                    continuation.resume(
                        TranscodeOutcome.Failure(
                            TranscodeFailure(FailureCode.CANCELED, "Conversion canceled."),
                        ),
                    )
                }
            }
        }
    }

    private fun clearActive() {
        transformer = null
        activeContinuation = null
        activeOutput = null
    }

    private fun audioProcessors(request: TranscodeRequest): List<AudioProcessor> {
        if (request.probe.audioCodec == null) return emptyList()
        val processors = mutableListOf<AudioProcessor>()
        val inputChannels = request.probe.audioChannels?.takeIf { it > 0 } ?: 2
        if (inputChannels != request.spec.audioChannels) {
            val mixer = ChannelMixingAudioProcessor()
            val matrix = if (inputChannels == 1) {
                ChannelMixingMatrix.createForConstantGain(1, request.spec.audioChannels)
            } else {
                val coefficients = FloatArray(inputChannels * request.spec.audioChannels)
                coefficients[0] = 1f
                coefficients[request.spec.audioChannels + 1] = 1f
                ChannelMixingMatrix(inputChannels, request.spec.audioChannels, coefficients)
            }
            mixer.putChannelMixingMatrix(matrix)
            processors += mixer
        }
        val resampler = SonicAudioProcessor().apply {
            setOutputSampleRateHz(request.spec.audioSampleRate)
        }
        processors += resampler
        return processors
    }

    private companion object {
        const val MAX_ERROR_DETAIL_LENGTH = 8_000
    }
}
