package com.buco7854.opentv.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.buco7854.opentv.core.log.CoreLog
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.repo.AccountRepository
import com.buco7854.opentv.core.xtream.XtreamApi
import com.buco7854.opentv.data.createRoomStorage
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import com.sun.net.httpserver.HttpServer
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamingPipelineReviewTest {

    @Test
    fun `connection limits match an exact Xtream username path segment`() = runTest {
        val root = Files.createTempDirectory("connection-limits")
        val storage = createRoomStorage(root.resolve("catalog.db").toString())
        try {
            storage.playlists.insert(
                Playlist(
                    name = "Short username",
                    url = null,
                    xtreamBase = "https://provider.example:443",
                    xtreamUser = "ann",
                    xtreamPass = "first",
                )
            )
            storage.playlists.insert(
                Playlist(
                    name = "Stale password for same username",
                    url = null,
                    xtreamBase = "https://provider.example:443",
                    xtreamUser = "joann",
                    xtreamPass = "old-password",
                )
            )
            storage.playlists.insert(
                Playlist(
                    name = "Actual provider account",
                    url = null,
                    xtreamBase = "https://provider.example:443",
                    xtreamUser = "joann",
                    xtreamPass = "second",
                )
            )
            val account = AccountRepository(
                XtreamApi { url ->
                    val limit = when {
                        "password=second" in url -> 7
                        "username=joann" in url -> 3
                        else -> 1
                    }
                    """{"user_info":{"auth":"1","status":"Active","max_connections":"$limit"}}"""
                },
                CoreLog { _, _ -> },
            )
            val limits = ProviderConnectionLimits(storage, account, fallback = 2)

            assertEquals(
                7,
                limits.forUrl("https://provider.example:443/live/joann/second/42.ts"),
            )
        } finally {
            storage.close()
            deleteTree(root)
        }
    }

    @Test
    fun `concurrent viewers cannot both win the provider's final seat`() {
        val connections = ProviderConnections()
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(16)
        try {
            val results = (0 until 32).map { index ->
                executor.submit<Boolean> {
                    start.await()
                    connections.tryOpenStream(
                        "viewer-$index",
                        "provider",
                        "stream-$index",
                        1,
                    ) {}
                }
            }
            start.countDown()
            assertEquals(1, results.count { it.get(2, TimeUnit.SECONDS) })
            assertEquals(1, connections.distinctStreams("provider", null))
        } finally {
            executor.shutdownNow()
            connections.closeAll()
        }
    }

    @Test
    fun `an idle reaper snapshot cannot release a stream revived by a request`() {
        val now = AtomicLong(0)
        val connections = ProviderConnections(ServerClock(now::get))
        val gate = StreamGate(connections, ServerClock(now::get))
        try {
            assertTrue(gate.admit("viewer", "provider", 1))
            val staleSnapshot = now.get()
            now.set(25_000)
            gate.touch("viewer")

            gate.releaseIfStillIdle("viewer", staleSnapshot)

            assertTrue(connections.isOpen("viewer"), "stale reaper decision removed a live seat")
            assertEquals(1, connections.distinctStreams("provider", null))
        } finally {
            gate.close()
            connections.closeAll()
        }
    }

    @Test
    fun `a preferred audio label resolves against the new episode track order`() {
        val connections = ProviderConnections()
        val runner = MediaProcessRunner { request ->
            Files.writeString(request.stdoutFile, """
                {"format":{"duration":"120"},
                 "streams":[
                   {"index":0,"codec_type":"video","codec_name":"h264"},
                   {"index":1,"codec_type":"audio","codec_name":"aac","channels":2,"tags":{"language":"fra"}},
                   {"index":2,"codec_type":"audio","codec_name":"aac","channels":2,"tags":{"language":"eng"}}
                 ]}
            """.trimIndent())
            MemoryProcess()
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            val result = remux.start(
                "https://provider.example/series/two.mkv",
                1, MediaCapabilities.BROWSER, false, 1, "viewer", emptySet(),
                audioLabel = "Français · AC3 · 5.1",
            )
            assertEquals(0, result.audioIndex)
            assertTrue(result.audioTracks[result.audioIndex].startsWith("Français"))
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `a remux launch failure releases the provider seat`() = testApplication {
        val connections = ProviderConnections()
        val runner = MediaProcessRunner { request ->
            if (request.command.first() == "ffprobe") {
                Files.writeString(request.stdoutFile, playableProbe)
                MemoryProcess()
            } else {
                throw IllegalStateException("ffmpeg failed to start")
            }
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        val result = remux.start(
            "https://provider.example/movie.mkv",
            0,
            MediaCapabilities.BROWSER,
            false,
            1,
            "viewer",
            emptySet(),
        )
        application {
            routing {
                get("/") {
                    remux.segment(result.id, 0, call)
                }
            }
        }

        try {
            client.get("/")
            assertFalse(
                connections.isOpen(result.id),
                "a failed ProcessBuilder.start must not strand the reserved provider seat",
            )
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `remux failures never return provider user info credentials`() = testApplication {
        val connections = ProviderConnections()
        val source =
            "https://secret-user:secret-pass@provider.example/movie/secret-user/secret-pass/1.mkv"
        val runner = MediaProcessRunner { request ->
            if (request.command.first() == "ffprobe") {
                Files.writeString(request.stdoutFile, playableProbe)
            } else {
                Files.writeString(request.appendStderrFile, "ffmpeg failed to read $source")
            }
            MemoryProcess()
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            val result = remux.start(
                source,
                0,
                MediaCapabilities.BROWSER,
                false,
                2,
                "viewer",
                emptySet(),
            )
            application {
                routing {
                    get("/") { remux.segment(result.id, 0, call) }
                }
            }

            val response = client.get("/")
            assertEquals(HttpStatusCode.BadGateway, response.status)
            val body = response.bodyAsText()
            assertFalse("secret-user" in body, body)
            assertFalse("secret-pass" in body, body)
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `timeshift and seekable remuxes never share one session`() {
        val connections = ProviderConnections()
        val runner = MediaProcessRunner { request ->
            request.stdoutFile?.let { Files.writeString(it, playableProbe) }
            MemoryProcess()
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            val seekable = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER,
                false, 2, "viewer", emptySet(),
            )
            val timeshift = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER,
                true, 2, "viewer", emptySet(),
            )
            assertTrue(seekable.id != timeshift.id)
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `a prepared remux adopts a reduced provider connection limit`() {
        val connections = ProviderConnections()
        val runner = MediaProcessRunner { request ->
            request.stdoutFile?.let { Files.writeString(it, playableProbe) }
            MemoryProcess()
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            val first = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER,
                false, 4, "viewer", emptySet(),
            )
            val reused = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER,
                false, 1, "viewer", emptySet(),
            )
            assertEquals(first.id, reused.id)
            assertEquals(1, remux.diagnostics(reused.id)?.connectionLimit)
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `an out of range remux segment is refused before opening a provider connection`() =
        testApplication {
            val connections = ProviderConnections()
            val runner = MediaProcessRunner { request ->
                if (request.command.first() == "ffprobe") {
                    Files.writeString(request.stdoutFile, playableProbe)
                }
                MemoryProcess()
            }
            val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
            val result = remux.start(
                "https://provider.example/movie.mkv",
                0,
                MediaCapabilities.BROWSER,
                false,
                1,
                "viewer",
                emptySet(),
            )
            application {
                routing {
                    get("/") {
                        remux.segment(result.id, Int.MAX_VALUE, call)
                    }
                }
            }

            try {
                assertEquals(HttpStatusCode.NotFound, client.get("/").status)
                assertFalse(connections.isOpen(result.id))
            } finally {
                remux.close()
                connections.closeAll()
            }
        }

    @Test
    fun `pruning respects overlapping fragment readers and releases cancelled readers`() = runTest {
        val root = Files.createTempDirectory("remux-prune")
        try {
            val session = remuxSession(root)
            val fragment = Files.write(session.segmentFile(0), byteArrayOf(1))
            val next = Files.write(session.segmentFile(1), byteArrayOf(2))
            session.withSegment(0) {
                val other = async { session.withSegment(0) { delay(10_000) } }
                kotlinx.coroutines.yield()
                session.pruneThrough(1)
                assertFalse(Files.exists(next))
                other.cancelAndJoin()
                session.pruneThrough(0)
                assertTrue(Files.exists(fragment))
            }
            session.pruneThrough(0)
            assertFalse(Files.exists(fragment))
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `shorter read ahead on rapid restarts respects ffmpeg support and normal startup`() {
        fun support(version: String) = FfmpegSupport(MediaProcessRunner {
            MemoryProcess("ffmpeg version $version\n".toByteArray())
        })
        val builder = RemuxCommandBuilder({ "OpenTV" }, "libx264", "veryfast", support("n8.1.4"))
        fun burst(rapid: Boolean, duration: Double = 5.0): String {
            val session = remuxSession(java.nio.file.Path.of("."), duration)
            val command = builder.build(session, 1, rapidRestart = rapid)
            return command[command.indexOf("-readrate_initial_burst") + 1]
        }
        assertEquals("30", burst(false))
        assertEquals("10", burst(true))
        assertEquals("18", burst(true, duration = 19.5))
        assertEquals("30", burst(true, duration = 62.5))
        assertEquals(listOf("-readrate", "1.5"), support("5.1").readrateArgs(10))
        assertTrue(support("4.4").readrateArgs(10).isEmpty())
    }

    @Test
    fun `a stale fragment request cannot stop the replacement process after seeking`() = testApplication {
        val http = ServerHttp()
        val connections = ProviderConnections()
        val processes = CopyOnWriteArrayList<LatchingProcess>()
        val runner = MediaProcessRunner { request ->
            when {
                "-version" in request.command -> MemoryProcess()
                request.command.first() == "ffprobe" -> {
                    Files.writeString(request.stdoutFile, playableProbe)
                    MemoryProcess()
                }
                else -> {
                    val start = request.command[request.command.indexOf("-start_number") + 1].toInt()
                    if (start > 0) {
                        val segment = requireNotNull(request.workingDirectory).resolve("main$start.m4s")
                        Files.write(segment, byteArrayOf(1))
                    }
                    LatchingProcess().also(processes::add)
                }
            }
        }
        val remux = RemuxService(http, connections, processRunner = runner)
        try {
            val result = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER, false, 1, "viewer", emptySet(),
            )
            application {
                install(ContentNegotiation) { json() }
                routing {
                    get("/video/{segment}") { remux.segment(result.id, call.parameters["segment"]!!.toInt(), call) }
                }
            }
            withTimeout(3_000) {
                val previous = async { client.get("/video/0") }
                while (processes.isEmpty()) delay(10)
                val jumps = (1..10).flatMap { listOf(31 - it, it) }
                for (jump in jumps) {
                    assertEquals(HttpStatusCode.OK, client.get("/video/$jump").status)
                }
                assertEquals(HttpStatusCode.ServiceUnavailable, previous.await().status)
                assertEquals(jumps.size + 1, processes.size)
                val sample = http.traffic.snapshot(connections)
                assertEquals(processes.size.toLong(), sample.remuxStarts)
                assertEquals(jumps.size.toLong(), sample.remuxRestarts)
                assertTrue(processes.dropLast(1).all { it.destroyed })
                assertTrue(processes.last().isAlive)
            }
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `room seeks serve overlapping fragments even when the furthest viewer arrives first`() = testApplication {
        val connections = ProviderConnections()
        lateinit var directory: Path
        val starts = CopyOnWriteArrayList<Int>()
        val runner = MediaProcessRunner { request ->
            when {
                "-version" in request.command -> MemoryProcess()
                request.command.first() == "ffprobe" -> {
                    Files.writeString(request.stdoutFile, playableProbe)
                    MemoryProcess()
                }
                else -> {
                    directory = requireNotNull(request.workingDirectory)
                    starts += request.command[request.command.indexOf("-start_number") + 1].toInt()
                    LatchingProcess()
                }
            }
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            // The test probe reports HEVC, which the browser transcodes in 3s fragments.
            val result = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER, false, 1, "room", emptySet(),
            )
            application {
                routing {
                    get("/video/{segment}") {
                        val n = call.parameters["segment"]!!.toInt()
                        remux.segment(result.id, n, call, roomSeekMs = if (n >= 20) 60_100L else null)
                    }
                }
            }
            withTimeout(4_000) {
                val ahead = async { client.get("/video/22") }
                while (starts.isEmpty()) delay(5)
                assertEquals(listOf(20), starts.toList())
                val target = async { client.get("/video/20") }
                val next = async { client.get("/video/21") }
                delay(50)
                for (n in 20..22) Files.write(directory.resolve("main$n.m4s"), byteArrayOf(n.toByte()))
                for ((i, response) in listOf(target, next, ahead).withIndex()) {
                    assertEquals(HttpStatusCode.OK, response.await().status)
                    assertEquals(20 + i, response.await().bodyAsBytes().single().toInt())
                }
                assertEquals(listOf(20), starts.toList())

                // A seek can also be announced after a client has sent the fragment request.
                val early = async { client.get("/video/6") }
                while (starts.last() != 6) delay(5)
                val late = async { client.get("/video/5") }
                while (starts.last() != 5) delay(5)
                delay(100)
                for (n in 5..6) Files.write(directory.resolve("main$n.m4s"), byteArrayOf(n.toByte()))
                assertEquals(HttpStatusCode.OK, early.await().status)
                assertEquals(HttpStatusCode.OK, late.await().status)
                assertEquals(listOf(20, 6, 5), starts.toList())
            }
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `a resumed HLS init starts just one provider read at the requested fragment`() = testApplication {
        val connections = ProviderConnections()
        val starts = CopyOnWriteArrayList<Int>()
        val runner = MediaProcessRunner { request ->
            when {
                "-version" in request.command -> MemoryProcess()
                request.command.first() == "ffprobe" -> {
                    Files.writeString(request.stdoutFile, playableProbe)
                    MemoryProcess()
                }
                else -> {
                    val directory = requireNotNull(request.workingDirectory)
                    val start = request.command[request.command.indexOf("-start_number") + 1].toInt()
                    starts.add(start)
                    Files.write(directory.resolve("init.mp4"), byteArrayOf(1))
                    Files.write(directory.resolve("main$start.m4s"), byteArrayOf(2))
                    LatchingProcess()
                }
            }
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            val result = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER, false, 1, "viewer", emptySet(),
            )
            val grant = "?sid=viewer&g=test"
            application {
                routing {
                    get("/master.m3u8") { remux.master(result.id, call, grant) }
                    get("/main.m3u8") { remux.playlist(result.id, call, grant) }
                    get("/init.mp4") { remux.initSegment(result.id, call) }
                    get("/main30.m4s") { remux.segment(result.id, 30, call) }
                    get("/main34.m4s") { remux.segment(result.id, 34, call) }
                }
            }
            val query = "$grant&start=90.2"
            for (invalid in listOf("-1", "120", "NaN", "Infinity")) {
                assertFalse("start=" in client.get("/master.m3u8?start=$invalid").bodyAsText())
            }
            assertTrue("main.m3u8$query" in client.get("/master.m3u8$query").bodyAsText())
            val media = client.get("/main.m3u8$query").bodyAsText()
            assertTrue("init.mp4$query\"" in media)
            assertTrue("main30.m4s$grant\n" in media)
            assertEquals(HttpStatusCode.OK, client.get("/init.mp4$query").status)
            assertEquals(HttpStatusCode.OK, client.get("/main30.m4s$grant").status)
            assertEquals(listOf(30), starts.toList())
            // The producer has stopped advancing. A short forward seek must not
            // wait for it to read all the skipped segments at playback speed.
            withTimeout(2_000) {
                assertEquals(HttpStatusCode.OK, client.get("/main34.m4s$grant").status)
            }
            assertEquals(listOf(30, 34), starts.toList())
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `provider subtitle names stay on one HLS line`() {
        val subtitle = MediaStreamInfo(2, "subtitle", "subrip", null, "French\r#EXT-X-ENDLIST\n", null, false)
        assertEquals(listOf("French #EXT-X-ENDLIST"), MediaTrackLabels.subtitles(listOf(subtitle)))
    }

    @Test
    fun `subtitles stay ready across pruning, long keyframe intervals and idle pauses`() = testApplication {
        val connections = ProviderConnections()
        lateinit var sidecarFile: Path
        val runner = MediaProcessRunner { request ->
            when {
                "-version" in request.command -> MemoryProcess()
                request.command.first() == "ffprobe" -> {
                    Files.writeString(request.stdoutFile, """
                        {"format":{"duration":"120"},
                         "streams":[
                           {"index":0,"codec_type":"video","codec_name":"h264"},
                           {"index":1,"codec_type":"audio","codec_name":"aac"},
                           {"index":2,"codec_type":"subtitle","codec_name":"subrip"}
                         ]}
                    """.trimIndent())
                    MemoryProcess()
                }
                else -> {
                    val directory = requireNotNull(request.workingDirectory)
                    val start = request.command[request.command.indexOf("-start_number") + 1].toInt()
                    for (n in start..start + 8) {
                        Files.write(directory.resolve("main$n.m4s"), byteArrayOf(1))
                    }
                    // Copied video may cut only every eight seconds even though the
                    // remote source's playlist estimates a cut every two seconds.
                    val sidecar = buildString {
                        append("WEBVTT\n\n")
                        for (n in listOf(start, start + 12, start + 14)) {
                            val time = "%02d:%02d".format(Locale.ROOT, n * 2 / 60, n * 2 % 60)
                            append("$time.000 --> $time.900\nCue at segment $n\n\n")
                        }
                    }
                    sidecarFile = Files.writeString(directory.resolve("sub_0.vtt"), sidecar)
                    LatchingProcess()
                }
            }
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
        try {
            val result = remux.start(
                "https://provider.example/movie.mkv", 0, MediaCapabilities.BROWSER, false, 1, "viewer", emptySet(),
            )
            application {
                install(ContentNegotiation) { json() }
                routing {
                    get("/video/{segment}") { remux.segment(result.id, call.parameters["segment"]!!.toInt(), call) }
                    get("/subtitle/{segment}") {
                        remux.subtitleSegment(result.id, 0, call.parameters["segment"]!!.toInt(), call)
                    }
                }
            }

            suspend fun subtitle(n: Int) = withTimeout(2_000) {
                client.get("/subtitle/$n").bodyAsText()
            }
            for (start in listOf(0, 40)) {
                assertEquals(HttpStatusCode.OK, client.get("/video/$start").status)
                assertEquals(HttpStatusCode.OK, client.get("/video/${start + 8}").status)
                assertFalse("-->" in subtitle(start + 1))
                val response = subtitle(start)
                assertTrue("Cue at segment $start" in response, response)
                // hls.js requests the preceding window even when it contains no dialogue.
                assertFalse("-->" in subtitle(start + 11))
                assertTrue("Cue at segment ${start + 12}" in subtitle(start + 12))
            }
            // A line crossing into the next window must not hide a second line
            // which ffmpeg has yet to flush to that same window.
            Files.writeString(sidecarFile, "01:49.000 --> 01:50.200\nTrailing line\n\n", StandardOpenOption.APPEND)
            coroutineScope {
                val upcoming = async { subtitle(55) }
                delay(200)
                Files.writeString(sidecarFile, "01:50.300 --> 01:51.000\nNext line\n\n", StandardOpenOption.APPEND)
                delay(300)
                Files.writeString(sidecarFile, "01:51.100 --> 01:51.900\nLast line\n\n", StandardOpenOption.APPEND)
                val text = upcoming.await()
                assertTrue("Trailing line" in text && "Next line" in text && "Last line" in text, text)
            }
            connections.closeAll()
            // Revisiting buffered video should not wait for the current run at 40.
            assertFalse("-->" in subtitle(11))
            assertTrue("Cue at segment 12" in subtitle(12))
            assertFalse("-->" in subtitle(53))
            assertTrue("Cue at segment 54" in subtitle(54))
            assertFalse(connections.isOpen(result.id))
            // A later run's cues cannot prove that the gap before that run was silent.
            coroutineScope {
                val earlier = async { subtitle(20) }
                delay(200)
                assertEquals(HttpStatusCode.OK, client.get("/video/20").status)
                assertTrue("Cue at segment 20" in earlier.await())
            }
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `a naturally completed remux is reaped and releases its provider seat immediately`() =
        testApplication {
            val connections = ProviderConnections()
            val processes = CopyOnWriteArrayList<MemoryProcess>()
            val runner = MediaProcessRunner { request ->
                if (request.command.first() == "ffprobe") {
                    Files.writeString(request.stdoutFile, playableProbe)
                    MemoryProcess()
                } else {
                    val directory = requireNotNull(request.workingDirectory)
                    Files.write(directory.resolve("init.mp4"), byteArrayOf(1))
                    Files.write(directory.resolve("main0.m4s"), byteArrayOf(2))
                    MemoryProcess().also(processes::add)
                }
            }
            val remux = RemuxService(ServerHttp(), connections, processRunner = runner)
            val result = remux.start(
                "https://provider.example/movie.mkv",
                0,
                MediaCapabilities.BROWSER,
                false,
                1,
                "viewer",
                emptySet(),
            )
            application {
                routing {
                    get("/") {
                        remux.segment(result.id, 0, call)
                    }
                }
            }

            try {
                assertEquals(HttpStatusCode.OK, client.get("/").status)
                withTimeout(1_000) {
                    while (connections.isOpen(result.id)) delay(10)
                }
                assertTrue(processes.single().timedWaits > 0)
            } finally {
                remux.close()
                connections.closeAll()
            }
        }

    @Test
    fun `a timed out media probe is reaped before its reservation is released`() {
        val root = Files.createTempDirectory("probe-review")
        val processes = CopyOnWriteArrayList<TimeoutProcess>()
        var reservationClosed = false
        val probe = MediaProbe(
            ServerHttp(),
            MediaProcessRunner { TimeoutProcess().also(processes::add) },
            root,
        )

        try {
            assertFailsWith<IllegalStateException> {
                probe.inspect("https://provider.example/movie.mkv") {
                    AutoCloseable { reservationClosed = true }
                }
            }
            assertEquals(1, processes.size, "a stalled probe must not open the provider again")
            assertTrue(processes.all { it.destroyed })
            assertTrue(
                processes.all { it.timedWaits >= 2 },
                "a destroyed ffprobe was never waited on/reaped",
            )
            assertTrue(reservationClosed)
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `an interrupted quick probe does not launch a second provider process`() {
        val root = Files.createTempDirectory("probe-interrupt-review")
        var starts = 0
        val process = InterruptingProcess()
        val probe = MediaProbe(
            ServerHttp(),
            MediaProcessRunner { request ->
                starts++
                Files.writeString(request.stdoutFile, playableProbe)
                if (starts == 1) process else MemoryProcess()
            },
            root,
        )
        try {
            assertFailsWith<InterruptedException> {
                probe.inspect("https://provider.example/movie.mkv")
            }
            assertEquals(1, starts)
            assertTrue(process.destroyed)
        } finally {
            Thread.interrupted()
            deleteTree(root)
        }
    }

    @Test
    fun `a cancelled quick probe does not launch a second provider process`() {
        val root = Files.createTempDirectory("probe-cancel")
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val probe = MediaProbe(
            ServerHttp(),
            MediaProcessRunner {
                starts.incrementAndGet()
                throw CancellationException("request cancelled")
            },
            root,
        )
        try {
            assertFailsWith<CancellationException> {
                probe.inspect("https://provider.example/movie/user/pass/1.mp4")
            }
            assertEquals(1, starts.get(), "cancellation incorrectly launched the unbounded retry")
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `an empty probe cannot be mistaken for a direct playable source`() {
        val connections = ProviderConnections()
        val runner = MediaProcessRunner { request ->
            request.stdoutFile?.let {
                Files.writeString(it, """{"streams":[],"format":{"duration":"120.0"}}""")
            }
            MemoryProcess()
        }
        val remux = RemuxService(ServerHttp(), connections, processRunner = runner)

        try {
            assertFailsWith<IllegalStateException> {
                remux.start(
                    "https://provider.example/not-media",
                    0,
                    MediaCapabilities.BROWSER,
                    false,
                    1,
                    "viewer",
                    emptySet(),
                )
            }
        } finally {
            remux.close()
            connections.closeAll()
        }
    }

    @Test
    fun `non finite and absurd segment plans are rejected`() {
        val root = Files.createTempDirectory("segment-plan-review")
        val probe = MediaProbe(ServerHttp(), MediaProcessRunner { MemoryProcess() }, root)
        try {
            assertFailsWith<IllegalArgumentException> {
                probe.segmentStarts(null, 2.0, Double.NaN)
            }
            assertFailsWith<IllegalArgumentException> {
                probe.segmentStarts(null, 2.0, 200_003.0)
            }
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `remux playlists use protocol decimal points regardless of server locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.FRANCE)
        try {
            val root = Files.createTempDirectory("playlist-locale-review")
            try {
                val session = remuxSession(root)
                val playlist = RemuxPlaylists.media(session)
                assertTrue("#EXTINF:2.500000," in playlist, playlist)
                assertFalse("#EXTINF:2,500000," in playlist, playlist)
            } finally {
                deleteTree(root)
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `cached subtitles retain dialogue across seeks without borrowing future coverage`() {
        val root = Files.createTempDirectory("subtitle-seeks")
        try {
            val store = SubtitleCueStore(root)
            val later = "WEBVTT\n\n00:56.000 --> 00:57.000\nLater\n"
            val earlier = "WEBVTT\n\n00:07.000 --> 00:08.000\nEarlier\n"
            store.merge("movie", 0, later)
            val snapshot = store.merge("movie", 0, earlier)
            assertEquals(listOf(7.0, 56.0), snapshot.cues.map { it.start })
            assertEquals(7.0, snapshot.extractedThrough)
            assertTrue(snapshot === store.merge("movie", 0, earlier))
            assertEquals(56.0, store.merge("movie", 0, later).extractedThrough)
            assertTrue(store.merge("movie", 1, null).cues.isEmpty())
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `subtitle synchronization state stays bounded as sources are evicted`() {
        val root = Files.createTempDirectory("subtitle-lock-review")
        try {
            val store = SubtitleCueStore(root)
            repeat(600) { index ->
                store.merge(
                    "https://provider.example/movie/$index",
                    0,
                    "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\ncue $index\n",
                )
            }
            val locks = SubtitleCueStore::class.java.getDeclaredField("locks").run {
                isAccessible = true
                get(store)
            }
            val count = when (locks) {
                is Map<*, *> -> locks.size
                is Array<*> -> locks.size
                else -> error("Unknown subtitle lock collection")
            }
            assertTrue(count <= 64, "evicted subtitle sources leaked $count lock objects")
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `absolute urls hidden in HLS metadata are made opaque too`() {
        val cipher = testCipher()
        val connections = ProviderConnections()
        val gate = StreamGate(connections)
        val proxy = StreamProxy(ServerHttp(), cipher, gate) { 1 }
        val manifest = URI("https://provider.example/live/user/pass/index.m3u8")

        try {
            val rewritten = proxy.rewriteHls(
                """
                #EXTM3U
                #EXT-X-SESSION-DATA:DATA-ID="provider.help",VALUE="https://provider.example/live/user/pass/help"
                #EXT-X-SESSION-DATA:DATA-ID="provider.backup",VALUE="//provider.example/live/user/pass/backup"
                #EXTINF:6,
                segment.ts
                """.trimIndent(),
                manifest,
                "lease",
                "grant",
            )

            assertFalse("provider.example" in rewritten, rewritten)
            assertFalse("/live/user/pass/" in rewritten, rewritten)
        } finally {
            gate.close()
            connections.closeAll()
        }
    }

    @Test
    fun `stream proxy revalidates the lease while a long body is flowing`() {
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        upstream.createContext("/") { exchange ->
            val body = ByteArray(256 * 1024) { 7 }
            exchange.responseHeaders.add("Content-Type", "video/mp2t")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        upstream.start()

        val connections = ProviderConnections()
        val gate = StreamGate(connections)
        val proxy = StreamProxy(ServerHttp(), testCipher(), gate) { 1 }
        var validations = 0
        val target = "http://127.0.0.1:${upstream.address.port}/stream.ts"

        try {
            testApplication {
                application {
                    routing {
                        get("/") {
                            proxy.handle(
                                call,
                                StreamCapability(target, "lease"),
                                "grant",
                            ) { validations++ }
                        }
                    }
                }
                assertEquals(256 * 1024, client.get("/").bodyAsBytes().size)
            }
            assertTrue(validations > 1, "the lease was checked only before the long response")
        } finally {
            proxy.drop("lease")
            gate.close()
            connections.closeAll()
            upstream.stop(0)
        }
    }

    @Test
    fun `dropping a proxy lease closes an upstream still waiting for response headers`() =
        testApplication {
            val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val requestAccepted = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            val upstreamDisconnected = executor.submit<Boolean> {
                listener.accept().use { connection ->
                    val reader = connection.getInputStream()
                        .bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    requestAccepted.countDown()
                    connection.soTimeout = 1_000
                    try {
                        reader.read() == -1
                    } catch (_: SocketTimeoutException) {
                        false
                    }
                }
            }
            val connections = ProviderConnections()
            val gate = StreamGate(connections)
            val proxy = StreamProxy(ServerHttp(), testCipher(), gate) { 1 }
            application {
                routing {
                    get("/") {
                        proxy.handle(
                            call,
                            StreamCapability(
                                "http://127.0.0.1:${listener.localPort}/stream.ts",
                                "lease",
                            ),
                            "grant",
                        ) {}
                    }
                }
            }

            try {
                coroutineScope {
                    val response = async(Dispatchers.Default) {
                        client.get("/").bodyAsBytes()
                    }
                    assertTrue(requestAccepted.await(2, TimeUnit.SECONDS))

                    response.cancelAndJoin()
                    proxy.drop("lease")

                    assertTrue(
                        upstreamDisconnected.get(2, TimeUnit.SECONDS),
                        "revoked proxy lease left the provider request physically open",
                    )
                }
            } finally {
                proxy.drop("lease")
                proxy.close()
                listener.close()
                executor.shutdownNow()
                gate.close()
                connections.closeAll()
            }
        }

    @Test
    fun `proxy connection failures do not log provider credentials`() = testApplication {
        val connections = ProviderConnections()
        val gate = StreamGate(connections)
        val proxy = StreamProxy(ServerHttp(), testCipher(), gate) { 1 }
        val logger = LoggerFactory.getLogger("opentv") as Logger
        val appender = ListAppender<ILoggingEvent>().also {
            it.start()
            logger.addAppender(it)
        }
        try {
            application {
                install(ContentNegotiation) { json() }
                routing {
                    get("/") {
                        proxy.handle(
                            call,
                            StreamCapability(
                                "http://secret-user:secret-pass@127.0.0.1:1/live/secret-user/secret-pass/1.ts",
                                "lease",
                            ),
                            "grant",
                        ) {}
                    }
                }
            }

            assertEquals(HttpStatusCode.BadGateway, client.get("/").status)
            proxy.rewriteHls(
                "#EXTM3U\nhttps://elsewhere.example/segment.ts",
                URI("http://secret-user:secret-pass@127.0.0.1:1/live/secret-user/secret-pass/index.m3u8"),
                "lease",
            )
            val logged = appender.list.joinToString("\n") { it.formattedMessage }
            assertFalse("secret-user" in logged, logged)
            assertFalse("secret-pass" in logged, logged)
        } finally {
            logger.detachAppender(appender)
            appender.stop()
            proxy.drop("lease")
            gate.close()
            connections.closeAll()
        }
    }

    @Test
    fun `an unsatisfied upstream range remains a range response`() {
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        upstream.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Range", "bytes */100")
            exchange.sendResponseHeaders(416, -1)
            exchange.close()
        }
        upstream.start()
        val connections = ProviderConnections()
        val gate = StreamGate(connections)
        val proxy = StreamProxy(ServerHttp(), testCipher(), gate) { 1 }
        val target = "http://127.0.0.1:${upstream.address.port}/movie.mp4"

        try {
            testApplication {
                application {
                    routing {
                        get("/") {
                            proxy.handle(call, StreamCapability(target, "lease"), "grant") {}
                        }
                    }
                }
                val response = client.get("/")
                assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, response.status)
                assertEquals("bytes */100", response.headers["Content-Range"])
            }
        } finally {
            proxy.drop("lease")
            gate.close()
            connections.closeAll()
            upstream.stop(0)
        }
    }

    @Test
    fun `malformed HLS is rejected rather than reflected with a provider url`() {
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        upstream.createContext("/") { exchange ->
            val body = "broken https://provider.example/live/user/pass/segment.ts".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        upstream.start()
        val connections = ProviderConnections()
        val gate = StreamGate(connections)
        val proxy = StreamProxy(ServerHttp(), testCipher(), gate) { 1 }
        val target = "http://127.0.0.1:${upstream.address.port}/index.m3u8"

        try {
            testApplication {
                application {
                    install(ContentNegotiation) { json() }
                    routing {
                        get("/") {
                            proxy.handle(call, StreamCapability(target, "lease"), "grant") {}
                        }
                    }
                }
                val response = client.get("/")
                assertEquals(HttpStatusCode.BadGateway, response.status)
                assertFalse("provider.example" in response.bodyAsBytes().decodeToString())
            }
        } finally {
            proxy.drop("lease")
            gate.close()
            connections.closeAll()
            upstream.stop(0)
        }
    }

    @Test
    fun `audio transcoder revalidates while copying and drains its process`() = testApplication {
        val processes = CopyOnWriteArrayList<Process>()
        val commands = CopyOnWriteArrayList<List<String>>()
        val runner = MediaProcessRunner { request ->
            commands += request.command
            ProcessBuilder("sh", "-c", "head -c 262144 /dev/zero")
                .start()
                .also(processes::add)
        }
        val transcoder = AudioTranscoder(ServerHttp(), runner)
        var validations = 0
        application {
            routing {
                get("/") {
                    transcoder.stream(
                        "https://provider.example/live.ts",
                        call,
                        "lease",
                    ) { validations++ }
                }
            }
        }

        val bodySize = client.get("/").bodyAsBytes().size
        assertEquals(
            256 * 1024,
            bodySize,
            "validations=$validations processes=${processes.size} exit=${processes.singleOrNull()?.exitValue()}",
        )
        assertTrue(validations > 2, "only the two pre-response checks ran")
        assertFalse(processes.single().isAlive)
        val ffmpeg = commands.single()
        assertEquals("aac", ffmpeg[ffmpeg.indexOf("-c:a") + 1])
        assertEquals("256k", ffmpeg[ffmpeg.indexOf("-b:a") + 1])
        assertTrue(commands.none { it.first() == "ffprobe" })
    }

    @Test
    fun `audio rescue starts AAC directly instead of trusting another capability probe`() =
        testApplication {
            val commands = CopyOnWriteArrayList<List<String>>()
            val runner = MediaProcessRunner { request ->
                commands += request.command
                MemoryProcess(byteArrayOf(1))
            }
            val transcoder = AudioTranscoder(ServerHttp(), runner)
            application {
                routing {
                    get("/") {
                        transcoder.stream(
                            "https://provider.example/live.ts",
                            call,
                            "lease",
                        ) {}
                    }
                }
            }

            client.get("/").bodyAsBytes()
            val ffmpeg = commands.single()
            assertEquals("ffmpeg", ffmpeg.first())
            assertEquals("aac", ffmpeg[ffmpeg.indexOf("-c:a") + 1])
        }

    @Test
    fun `relay probe failure chooses safe AAC instead of an undecodable copy`() = testApplication {
        val commands = CopyOnWriteArrayList<List<String>>()
        val runner = MediaProcessRunner { request ->
            commands += request.command
            if (request.command.first() == "ffprobe") {
                request.stdoutFile?.let { Files.writeString(it, "") }
                MemoryProcess(exitCode = 1)
            } else {
                MemoryProcess(byteArrayOf(1))
            }
        }
        val connections = ProviderConnections()
        val relay = LiveRelay(ServerHttp(), connections, { true }, runner)
        application {
            routing {
                get("/") {
                    relay.stream(
                        call,
                        "https://provider.example/live.ts",
                        "room",
                        "provider.example",
                        1,
                        "lease",
                        MediaCapabilities.BROWSER,
                    ) {}
                }
            }
        }

        try {
            coroutineScope {
                val response = async { client.get("/").bodyAsBytes() }
                withTimeout(2_000) {
                    while (commands.none { it.first() == "ffmpeg" }) delay(10)
                }
                relay.close()
            response.await()
            }
            val ffmpeg = commands.first { it.first() == "ffmpeg" }
            assertEquals("aac", ffmpeg[ffmpeg.indexOf("-c:a") + 1])
            assertEquals("256k", ffmpeg[ffmpeg.indexOf("-b:a") + 1])
            assertTrue(
                ffmpeg.windowed(2).contains(listOf("-map", "0:a:0?")),
                "the relay probed a:0 but allowed ffmpeg to auto-select a different audio track",
            )
        } finally {
            relay.close()
            connections.closeAll()
        }
    }

    @Test
    fun `closing a relay during its codec probe kills the probe without launching ffmpeg`() =
        testApplication {
            val probe = LatchingProcess()
            val commands = CopyOnWriteArrayList<List<String>>()
            val runner = MediaProcessRunner { request ->
                commands += request.command
                if (request.command.first() == "ffprobe") probe else MemoryProcess()
            }
            val connections = ProviderConnections()
            val relay = LiveRelay(ServerHttp(), connections, { true }, runner)
            application {
                routing {
                    get("/") {
                        relay.stream(
                            call, "https://provider.example/live.ts", "room", "provider", 1,
                            "lease", MediaCapabilities.BROWSER,
                        ) {}
                    }
                }
            }

            coroutineScope {
                val response = async { client.get("/").bodyAsBytes() }
                try {
                    withTimeout(1_000) { while (commands.isEmpty()) delay(10) }
                    relay.close()
                    withTimeout(1_000) { while (!probe.destroyed) delay(10) }
                    assertTrue(commands.none { it.first() == "ffmpeg" })
                } finally {
                    probe.destroyForcibly()
                    relay.close()
                    runCatching { response.await() }
                    connections.closeAll()
                }
            }
        }

    @Test
    fun `closing a relay cancels an upstream request still waiting for response headers`() =
        testApplication {
            val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val requestAccepted = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            val upstreamDisconnected = executor.submit<Boolean> {
                listener.accept().use { connection ->
                    val reader = connection.getInputStream()
                        .bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    requestAccepted.countDown()
                    connection.soTimeout = 1_000
                    try {
                        reader.read() == -1
                    } catch (_: SocketTimeoutException) {
                        false
                    }
                }
            }
            val connections = ProviderConnections()
            val relay = LiveRelay(ServerHttp(), connections, { false })
            application {
                routing {
                    get("/") {
                        relay.stream(
                            call,
                            "http://127.0.0.1:${listener.localPort}/live.ts",
                            "room",
                            "provider",
                            1,
                            "lease",
                            MediaCapabilities.BROWSER,
                        ) {}
                    }
                }
            }

            try {
                coroutineScope {
                    val response = async(Dispatchers.Default) {
                        runCatching { client.get("/").bodyAsBytes() }
                    }
                    assertTrue(requestAccepted.await(2, TimeUnit.SECONDS))

                    relay.close()

                    assertTrue(
                        upstreamDisconnected.get(2, TimeUnit.SECONDS),
                        "relay retirement released its seat but left the physical HTTP request open",
                    )
                    response.await()
                }
            } finally {
                relay.close()
                listener.close()
                executor.shutdownNow()
                connections.closeAll()
            }
        }

    @Test
    fun `a changed room capability retires the previous physical relay before starting another`() =
        testApplication {
            val ffmpegs = CopyOnWriteArrayList<BlockingProcess>()
            val runner = MediaProcessRunner { request ->
                if (request.command.first() == "ffprobe") {
                    request.stdoutFile?.let { Files.writeString(it, "aac\n") }
                    MemoryProcess("aac\n".toByteArray())
                } else {
                    BlockingProcess().also(ffmpegs::add)
                }
            }
            val connections = ProviderConnections()
            val relay = LiveRelay(ServerHttp(), connections, { true }, runner)
            val browser = MediaCapabilities.BROWSER
            val native = browser.copy(audio = browser.audio + "ac3", selectsTracksInBand = true)
            application {
                routing {
                    get("/browser") {
                        relay.stream(
                            call, "https://provider.example/live.ts", "room", "provider", 1,
                            "browser", browser,
                        ) {}
                    }
                    get("/native") {
                        relay.stream(
                            call, "https://provider.example/live.ts", "room", "provider", 1,
                            "native", native,
                        ) {}
                    }
                }
            }

            try {
                coroutineScope {
                    val first = async { client.get("/browser").bodyAsBytes() }
                    withTimeout(2_000) { while (ffmpegs.size < 1) delay(10) }
                    val second = async { client.get("/native").bodyAsBytes() }
                    withTimeout(2_000) { while (ffmpegs.size < 2) delay(10) }
                    assertTrue(
                        ffmpegs.first().destroyed,
                        "the old capability pipeline still held a second physical provider connection",
                    )
                    relay.close()
                    first.await()
                    second.await()
                }
            } finally {
                relay.close()
                connections.closeAll()
            }
        }

    private fun remuxSession(root: java.nio.file.Path, duration: Double = 5.0) = RemuxSession(
        id = "id",
        dir = root,
        url = "file:///movie.mkv",
        providerKey = "local",
        shareKey = "viewer",
        connectionLimit = 1,
        audioIndex = 0,
        durationSec = duration,
        segLenSec = 2.5,
        starts = listOf(0.0, 2.5),
        timeshift = false,
        transcodeVideo = false,
        videoCodec = "h264",
        audio = MediaStreamInfo(1, "audio", "aac", null, null, 2, false),
        subs = emptyList(),
        audioLabels = listOf("Audio 1"),
        subLabels = emptyList(),
        nativeVideoCopy = false,
        lastAccessMs = 0,
        startupStartedNs = 0,
        connectionLimitMs = 0,
        ffprobeMs = 0,
    )

    private fun testCipher() = StreamCipher(
        java.util.Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }),
    )

    private open class MemoryProcess(
        bytes: ByteArray = ByteArray(0),
        private val exitCode: Int = 0,
    ) : Process() {
        private val input = ByteArrayInputStream(bytes)
        @Volatile
        var destroyed = false
        var timedWaits = 0

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            timedWaits++
            return exitCode
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            timedWaits++
            return true
        }
        override fun exitValue(): Int = exitCode
        override fun destroy() {
            destroyed = true
            input.close()
        }
        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
        override fun isAlive(): Boolean = false
    }

    private class TimeoutProcess : MemoryProcess() {
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            timedWaits++
            return destroyed
        }

        override fun exitValue(): Int {
            if (!destroyed) throw IllegalThreadStateException()
            return 137
        }

        override fun isAlive(): Boolean = !destroyed
    }

    private class InterruptingProcess : MemoryProcess() {
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            throw InterruptedException("cancelled")
        }

        override fun isAlive(): Boolean = !destroyed
    }

    private class BlockingProcess : Process() {
        private val input = java.io.PipedInputStream()
        private val output = java.io.PipedOutputStream(input)
        @Volatile
        var destroyed = false
        var timedWaits = 0

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            while (!destroyed) Thread.sleep(10)
            return 137
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            timedWaits++
            return destroyed
        }
        override fun exitValue(): Int {
            if (!destroyed) throw IllegalThreadStateException()
            return 137
        }
        override fun destroy() {
            destroyed = true
            runCatching { output.close() }
            runCatching { input.close() }
        }
        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
        override fun isAlive(): Boolean = !destroyed
    }

    private class LatchingProcess : Process() {
        @Volatile
        var destroyed = false

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            while (!destroyed) Thread.sleep(10)
            return 137
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!destroyed && System.nanoTime() < deadline) Thread.sleep(10)
            return destroyed
        }
        override fun exitValue(): Int {
            if (!destroyed) throw IllegalThreadStateException()
            return 137
        }
        override fun destroy() {
            destroyed = true
        }
        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
        override fun isAlive(): Boolean = !destroyed
    }

    private fun deleteTree(root: java.nio.file.Path) {
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    private companion object {
        val playableProbe = """
            {
              "streams": [
                {"index":0,"codec_type":"video","codec_name":"hevc"},
                {"index":1,"codec_type":"audio","codec_name":"aac","channels":2}
              ],
              "format":{"duration":"120.0"}
            }
        """.trimIndent()
    }
}
