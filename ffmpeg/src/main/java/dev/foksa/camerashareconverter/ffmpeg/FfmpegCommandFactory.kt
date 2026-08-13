package dev.foksa.camerashareconverter.ffmpeg

import dev.foksa.camerashareconverter.transcoder.ExportSpec
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import java.util.Locale
import kotlin.math.roundToInt

internal object FfmpegCommandFactory {
    fun build(
        input: String,
        output: String,
        probe: MediaProbe,
        spec: ExportSpec,
        profile: String,
    ): Array<String> {
        val frameRate = decimal(spec.frameRate)
        val filters = buildList {
            if (probe.interlaced) add("bwdif=mode=send_frame:parity=auto:deint=interlaced")
            add("scale=w=${spec.width}:h=${spec.height}:flags=lanczos+accurate_rnd+full_chroma_int")
            add("colorspace=all=bt709:range=tv:iall=bt709:irange=tv:format=yuv420p:dither=fsb")
            add("fps=fps=$frameRate:round=near")
            add("setsar=1")
        }.joinToString(",")

        return buildList {
            addAll(listOf("-hide_banner", "-nostdin", "-y", "-loglevel", "info"))
            addAll(listOf("-autorotate", "-i", input))
            addAll(listOf("-map", "0:v:0", "-map", "0:a:0?", "-map_metadata", "0"))
            addAll(listOf("-sn", "-dn", "-vf", filters))
            addAll(listOf("-c:v", "h264_mediacodec", "-profile:v", profile))
            addAll(listOf("-level:v", if (spec.frameRate > 30.001) "4.2" else "4.0"))
            addAll(listOf("-pix_fmt", "yuv420p", "-bitrate_mode", "vbr"))
            addAll(listOf("-b:v", spec.videoBitrate.toString(), "-g", (spec.frameRate * 2).roundToInt().coerceAtLeast(1).toString()))
            addAll(listOf("-bf", "0", "-tag:v", "avc1", "-fps_mode", "cfr"))
            addAll(listOf("-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-color_range", "tv"))

            if (probe.audioCodec != null) {
                val pan = if ((probe.audioChannels ?: 2) <= 1) {
                    "pan=stereo|c0=c0|c1=c0"
                } else {
                    "pan=stereo|c0=c0|c1=c1"
                }
                addAll(listOf("-af", "$pan,aresample=${spec.audioSampleRate}"))
                addAll(listOf("-c:a", "aac", "-profile:a", "aac_low"))
                addAll(listOf("-b:a", spec.audioBitrate.toString(), "-ar", spec.audioSampleRate.toString(), "-ac", "2"))
            }

            addAll(listOf("-metadata:s:v:0", "rotate=0", "-movflags", "+faststart+use_metadata_tags", "-f", "mp4", output))
        }.toTypedArray()
    }

    private fun decimal(value: Double): String = String.format(Locale.US, "%.6f", value)
        .trimEnd('0')
        .trimEnd('.')
}
