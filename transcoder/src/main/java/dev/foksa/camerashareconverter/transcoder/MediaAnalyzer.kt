package dev.foksa.camerashareconverter.transcoder

import android.net.Uri
import kotlinx.coroutines.CancellationException

class MediaAnalyzer(
    private val platformProbe: PlatformMediaProbe,
    private val nativeBridge: NativeMediaBridge?,
) {
    suspend fun analyze(uri: Uri): Result<MediaProbe> {
        val native = nativeBridge
        if (native?.isAvailable == true) {
            try {
                native.probe(uri)?.let { return Result.success(it) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // The platform probe is deliberately conservative when native probing fails.
            }
        }
        return platformProbe.probe(uri)
    }
}
