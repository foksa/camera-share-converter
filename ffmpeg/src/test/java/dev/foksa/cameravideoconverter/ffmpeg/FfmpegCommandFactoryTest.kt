package dev.foksa.cameravideoconverter.ffmpeg

import dev.foksa.cameravideoconverter.transcoder.ChromaSampling
import dev.foksa.cameravideoconverter.transcoder.ExportSpec
import dev.foksa.cameravideoconverter.transcoder.MediaProbe
import dev.foksa.cameravideoconverter.transcoder.TransferCharacteristic
import dev.foksa.cameravideoconverter.transcoder.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegCommandFactoryTest {
    @Test
    fun buildsSharePresetWithMediaCodecAndFastStart() {
        val arguments = command(probe(), ExportSpec.forProbe(probe()))

        assertOption(arguments, "-c:v", "h264_mediacodec")
        assertOption(arguments, "-profile:v", "high")
        assertOption(arguments, "-bitrate_mode", "vbr")
        assertOption(arguments, "-pix_fmt", "yuv420p")
        assertOption(arguments, "-b:v", "15000000")
        assertOption(arguments, "-c:a", "aac")
        assertOption(arguments, "-profile:a", "aac_low")
        assertOption(arguments, "-ar", "48000")
        assertOption(arguments, "-ac", "2")
        assertOption(arguments, "-movflags", "+faststart")
        assertOption(arguments, "-loglevel", "warning")
        assertOption(arguments, "-map_metadata", "-1")
        assertOption(arguments, "-map_metadata:s:v:0", "-1")
        assertEquals("-i", arguments[arguments.indexOf("-autorotate") + 1])
        assertTrue(option(arguments, "-vf").contains("colorspace=all=bt709"))
        assertTrue(option(arguments, "-vf").contains("format=yuv420p:dither=fsb"))
        assertTrue(option(arguments, "-vf").contains("fps=fps=60:round=near"))
    }

    @Test
    fun deinterlacesAndUsesOnlyFirstTwoAudioChannels() {
        val arguments = command(probe(interlaced = true, audioChannels = 4))

        assertTrue(option(arguments, "-vf").startsWith("bwdif="))
        assertEquals("pan=stereo|c0=c0|c1=c1,aresample=48000", option(arguments, "-af"))
    }

    @Test
    fun duplicatesMonoAndKeepsOptionalAudioEncodingConfigured() {
        val mono = command(probe(audioChannels = 1))
        assertEquals("pan=stereo|c0=c0|c1=c0,aresample=48000", option(mono, "-af"))

        val silent = command(probe(audioCodec = null, audioChannels = null))
        assertTrue(silent.contains("-af"))
        assertTrue(silent.contains("-c:a"))
    }

    @Test
    fun acceptsProfileAsAControlledRetryParameter() {
        val arguments = command(probe(), profile = "baseline")
        assertOption(arguments, "-profile:v", "baseline")
    }

    @Test
    fun buildsSeekedDeinterlacedJpegThumbnail() {
        val arguments = FfmpegCommandFactory.buildThumbnail(
            input = "ffkitsaf:42",
            output = "/tmp/thumbnail.pending",
            probe = probe(interlaced = true),
            positionMs = 1_250,
        )

        assertOption(arguments, "-ss", "1.25")
        assertOption(arguments, "-c:v", "mjpeg")
        assertOption(arguments, "-q:v", "3")
        assertOption(arguments, "-f", "image2")
        assertTrue(option(arguments, "-vf").startsWith("bwdif="))
        assertTrue(option(arguments, "-vf").contains("force_original_aspect_ratio=decrease"))
        assertEquals("/tmp/thumbnail.pending", arguments.last())
    }

    private fun command(
        probe: MediaProbe,
        spec: ExportSpec = ExportSpec.forProbe(probe),
        profile: String = "high",
    ): Array<String> = FfmpegCommandFactory.build(
        input = "ffkitsaf:42",
        output = "/tmp/output file.mp4",
        probe = probe,
        spec = spec,
        profile = profile,
    )

    private fun option(arguments: Array<String>, name: String): String {
        val index = arguments.indexOf(name)
        require(index >= 0 && index + 1 < arguments.size) { "Missing option $name" }
        return arguments[index + 1]
    }

    private fun assertOption(arguments: Array<String>, name: String, value: String) {
        assertEquals(value, option(arguments, name))
    }

    private fun probe(
        interlaced: Boolean = false,
        audioCodec: String? = "pcm_s24le",
        audioChannels: Int? = 2,
    ) = MediaProbe(
        codec = VideoCodec.HEVC,
        codecLabel = "HEVC",
        profileLabel = "Main 10",
        width = 3840,
        height = 2160,
        rotationDegrees = 0,
        frameRate = 120.0,
        durationMs = 5_000,
        bitDepth = 10,
        chromaSampling = ChromaSampling.YUV422,
        transfer = TransferCharacteristic.BT709,
        encrypted = false,
        audioCodec = audioCodec,
        audioChannels = audioChannels,
        audioSampleRate = 48_000,
        creationTimeEpochMs = 1_700_000_000_000,
        sourceBitrate = 100_000_000,
        interlaced = interlaced,
    )
}
