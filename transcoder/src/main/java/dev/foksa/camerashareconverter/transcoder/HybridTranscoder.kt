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
            request.outputFile.delete()
            return TranscodeOutcome.Failure(TranscodeFailure(FailureCode.UNSUPPORTED_INPUT, it))
        }

        if (hardwareEngine.canHandle(request.probe)) {
            when (val outcome = runEngine(hardwareEngine, request, onProgress)) {
                is TranscodeOutcome.Success -> return outcome
                is TranscodeOutcome.Failure -> {
                    if (!nativeEngine.isAvailable || outcome.failure.code !in FALLBACK_FAILURES) return outcome
                    request.outputFile.delete()
                    onProgress(TranscodeProgress(0))
                }
            }
        }

        if (!nativeEngine.isAvailable) {
            request.outputFile.delete()
            return TranscodeOutcome.Failure(
                TranscodeFailure(
                    FailureCode.DECODER_UNAVAILABLE,
                    "This video needs the FFmpegKitNext software decoder, but the decoder pack could not be loaded on this device.",
                ),
            )
        }
        return runEngine(nativeEngine, request, onProgress)
    }

    override fun cancel() {
        active?.cancel()
    }

    private suspend fun runEngine(
        engine: TranscodeEngine,
        request: TranscodeRequest,
        onProgress: suspend (TranscodeProgress) -> Unit,
    ): TranscodeOutcome {
        active = engine
        return try {
            engine.transcode(request, onProgress)
        } finally {
            if (active === engine) active = null
        }
    }

    private companion object {
        val FALLBACK_FAILURES = setOf(FailureCode.DECODER_UNAVAILABLE, FailureCode.ENGINE_ERROR)
    }
}
