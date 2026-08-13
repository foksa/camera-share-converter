package dev.foksa.camerashareconverter.transcoder

class HybridTranscoder(
    private val hardwareEngine: TranscodeEngine,
    private val nativeEngine: NativeMediaBridge,
) : TranscodeEngine {
    override val name: String = "Hybrid"

    @Volatile
    private var active: TranscodeEngine? = null

    override fun canHandle(probe: MediaProbe): Boolean =
        probe.rejectionReason == null && (hardwareEngine.canHandle(probe) || nativeEngine.canHandle(probe))

    override suspend fun transcode(
        request: TranscodeRequest,
        onProgress: suspend (TranscodeProgress) -> Unit,
    ): TranscodeOutcome {
        request.probe.rejectionReason?.let {
            return TranscodeOutcome.Failure(TranscodeFailure(FailureCode.UNSUPPORTED_INPUT, it))
        }

        if (hardwareEngine.canHandle(request.probe)) {
            active = hardwareEngine
            when (val outcome = hardwareEngine.transcode(request, onProgress)) {
                is TranscodeOutcome.Success -> return outcome
                is TranscodeOutcome.Failure -> {
                    if (!nativeEngine.isAvailable || outcome.failure.code == FailureCode.CANCELED) return outcome
                    request.outputFile.delete()
                    onProgress(TranscodeProgress(0))
                }
            }
        }

        if (!nativeEngine.isAvailable) {
            return TranscodeOutcome.Failure(
                TranscodeFailure(
                    FailureCode.DECODER_UNAVAILABLE,
                    "This video needs the FFmpegKitNext software decoder, but the decoder pack could not be loaded on this device.",
                ),
            )
        }
        active = nativeEngine
        return nativeEngine.transcode(request, onProgress)
    }

    override fun cancel() {
        active?.cancel()
    }
}
