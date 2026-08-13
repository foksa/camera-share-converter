package dev.foksa.camerashareconverter.transcoder

import android.net.Uri

class MediaAnalyzer(
    private val platformProbe: PlatformMediaProbe,
    private val nativeBridge: NativeMediaBridge?,
) {
    suspend fun analyze(uri: Uri): Result<MediaProbe> {
        val native = nativeBridge
        if (native?.isAvailable == true) {
            runCatching { native.probe(uri) }.getOrNull()?.let { return Result.success(it) }
        }
        return platformProbe.probe(uri)
    }
}

