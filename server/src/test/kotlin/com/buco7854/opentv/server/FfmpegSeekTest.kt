package com.buco7854.opentv.server

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/** Set OPENTV_FFMPEG_TESTS=1 to exercise real libx264, AAC, fMP4 and WebVTT outputs. */
class FfmpegSeekTest {
    @Test
    fun copyAndTranscodeKeepDialogueOnTheSourceClockAfterASeek() {
        assumeTrue(System.getenv("OPENTV_FFMPEG_TESTS") == "1")
        val dir = Files.createTempDirectory("opentv-ffmpeg-test")
        try {
            Files.writeString(dir.resolve("captions.srt"), """
                1
                00:00:00,500 --> 00:00:01,500
                Before

                2
                00:00:36,500 --> 00:00:37,100
                <b>First</b>

                3
                00:00:37,200 --> 00:00:38,000
                Second
            """.trimIndent() + "\n")
            run(dir, listOf(
                "ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=128x72:rate=24:duration=42",
                "-f", "lavfi", "-i", "sine=duration=42", "-i", "captions.srt",
                "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-c:a", "ac3", "-c:s", "srt", "clip.mkv",
            ))
            val commands = RemuxCommandBuilder({ "OpenTV-Test" }, "libx264", "veryfast", FfmpegSupport(JvmMediaProcessRunner))
            for (transcode in listOf(false, true)) {
                val output = Files.createDirectory(dir.resolve(if (transcode) "encode" else "copy"))
                val length = if (transcode) 3 else 2
                val session = RemuxSession(
                    id = "test", dir = output, url = dir.resolve("clip.mkv").toString(),
                    providerKey = "local", shareKey = "test", connectionLimit = 1, audioIndex = 0,
                    durationSec = 42.0, segLenSec = length.toDouble(), starts = (0 until 42 step length).map(Int::toDouble),
                    timeshift = false, transcodeVideo = transcode, videoCodec = "h264",
                    audio = MediaStreamInfo(1, "audio", "ac3", null, null, 1, false),
                    subs = listOf(MediaStreamInfo(2, "subtitle", "subrip", null, null, null, false)),
                    audioLabels = listOf("Audio"), subLabels = listOf("English"), nativeVideoCopy = false,
                    lastAccessMs = 0, startupStartedNs = 0, connectionLimitMs = 0, ffprobeMs = 0,
                )
                val start = 36 / length
                run(output, commands.build(session, start))
                val vtt = Files.readString(output.resolve("sub_0.vtt"))
                val cues = SubtitleCueStore(output).merge(session.url, 0, vtt).cues
                assertEquals(2, cues.size, vtt)
                assertEquals(36.5, cues.first().start, .05)
                assertEquals(37.2, cues.last().start, .05)
                assertTrue("First" in cues.first().block && "Second" in cues.last().block)
                val first = Files.readAllBytes(session.initFile) + Files.readAllBytes(session.segmentFile(start))
                Files.write(output.resolve("first.mp4"), first)
                val probe = run(output, listOf(
                    "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,start_time", "-of", "csv=p=0", "first.mp4",
                ))
                val streams = probe.trim().lines().associate { it.substringBefore(',') to it.substringAfter(',').toDouble() }
                assertEquals(36.0, streams.getValue("h264"), .1)
                assertEquals(36.0, streams.getValue("aac"), .1)
                run(output, listOf("ffmpeg", "-v", "error", "-xerror", "-i", "first.mp4", "-f", "null", "-"))
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun run(dir: Path, command: List<String>): String {
        val log = dir.resolve("output.txt")
        val process = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "Timed out running ${command.first()}")
            val output = Files.readString(log)
            assertEquals(0, process.exitValue(), output)
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
