package com.buco7854.opentv.core.repo

import com.buco7854.opentv.core.log.CoreLog
import com.buco7854.opentv.core.model.Channel
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.model.Metadata
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.model.Programme
import com.buco7854.opentv.core.net.ConditionalFetcher
import com.buco7854.opentv.core.storage.EpgStore
import com.buco7854.opentv.core.storage.MetadataStore
import com.buco7854.opentv.core.storage.PlaylistStore
import com.buco7854.opentv.core.storage.Storage
import com.buco7854.opentv.core.xtream.XtreamApi
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XtreamRepositoryTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun slow_panel_epg_times_out_then_falls_back_without_immediate_retry() = runTest {
        val playlist = Playlist(
            id = 7,
            name = "Provider",
            url = null,
            epgUrl = "https://provider.example/xmltv.php",
            xtreamBase = "https://provider.example",
            xtreamUser = "alice",
            xtreamPass = "secret",
        )
        val fallback = Programme(
            playlistId = playlist.id,
            tvgId = "channel.epg",
            title = "Stored guide",
            description = null,
            startMs = 0,
            endMs = Long.MAX_VALUE,
        )
        val storage = storage(playlist, listOf(fallback))
        var panelRequests = 0
        val slowApi = XtreamApi {
            panelRequests++
            delay(30_000)
            """{"epg_listings":[]}"""
        }
        val log = CoreLog { _, _ -> }
        val epg = EpgRepository(storage, ConditionalFetcher { _, _, _ -> error("not fetched") })
        val repository = XtreamRepository(
            storage,
            slowApi,
            epg,
            AccountRepository(slowApi, log),
            log,
            clock = { currentTime },
        )
        val channel = Channel(
            playlistId = playlist.id,
            name = "Channel",
            url = "https://provider.example/live/alice/secret/42.ts",
            logo = null,
            groupTitle = "Live",
            tvgId = "channel.epg",
            kind = ChannelKind.LIVE,
            seriesKey = null,
            season = null,
            episode = null,
            position = 0,
            xtreamStreamId = 42,
        )

        assertEquals(listOf("Stored guide"), repository.guideFor(channel).map { it.title })
        assertEquals(4_000, currentTime)

        assertEquals(listOf("Stored guide"), repository.guideFor(channel).map { it.title })
        assertEquals(1, panelRequests)
        assertEquals(4_000, currentTime)

        advanceTimeBy(60_000)
        assertEquals(listOf("Stored guide"), repository.guideFor(channel).map { it.title })
        assertEquals(2, panelRequests)
        assertEquals(68_000, currentTime)
    }

    @Test
    fun invalid_catchup_interval_does_not_build_a_provider_url() = runTest {
        val playlist = Playlist(id = 7, name = "Provider", url = null)
        val storage = storage(playlist, emptyList())
        val api = XtreamApi { error("not fetched") }
        val log = CoreLog { _, _ -> }
        val repository = XtreamRepository(
            storage,
            api,
            EpgRepository(storage, ConditionalFetcher { _, _, _ -> error("not fetched") }),
            AccountRepository(api, log),
            log,
        )
        val channel = Channel(
            playlistId = playlist.id,
            name = "Channel",
            url = "https://provider.example/live.ts",
            logo = null,
            groupTitle = "Live",
            tvgId = "channel.epg",
            kind = ChannelKind.LIVE,
            seriesKey = null,
            season = null,
            episode = null,
            position = 0,
            catchupSource = "https://provider.example/archive/{utc}/{duration}.ts",
        )

        assertNull(repository.catchupUrlFor(channel, startMs = 200, endMs = 100))
        assertNull(repository.catchupUrlFor(channel, startMs = 100, endMs = 100))
        assertNull(repository.catchupUrlFor(channel, startMs = -1, endMs = Long.MAX_VALUE))
    }

    @Test
    fun catchup_template_uses_the_repository_clock_for_lutc() = runTest {
        val playlist = Playlist(id = 7, name = "Provider", url = null)
        val storage = storage(playlist, emptyList())
        val api = XtreamApi { error("not fetched") }
        val log = CoreLog { _, _ -> }
        val repository = XtreamRepository(
            storage,
            api,
            EpgRepository(storage, ConditionalFetcher { _, _, _ -> error("not fetched") }),
            AccountRepository(api, log),
            log,
            clock = { 10_000 },
        )
        val channel = Channel(
            playlistId = playlist.id,
            name = "Channel",
            url = "https://provider.example/live.ts",
            logo = null,
            groupTitle = "Live",
            tvgId = "channel.epg",
            kind = ChannelKind.LIVE,
            seriesKey = null,
            season = null,
            episode = null,
            position = 0,
            catchupSource = "https://provider.example/archive/{utc}/{lutc}.ts",
        )

        assertEquals(
            "https://provider.example/archive/1/10.ts",
            repository.catchupUrlFor(channel, startMs = 1_000, endMs = 2_000),
        )
    }

    @Test
    fun xtream_catchup_uses_server_info_timezone() = runTest {
        val playlist = Playlist(
            id = 7,
            name = "Provider",
            url = null,
            xtreamBase = "https://provider.example",
            xtreamUser = "alice",
            xtreamPass = "secret",
        )
        val storage = storage(playlist, emptyList())
        val api = XtreamApi {
            """{"user_info":{"status":"Active"},"server_info":{"timezone":"Europe/London"}}"""
        }
        val log = CoreLog { _, _ -> }
        val repository = XtreamRepository(
            storage,
            api,
            EpgRepository(storage, ConditionalFetcher { _, _, _ -> error("not fetched") }),
            AccountRepository(api, log, clock = { 0 }),
            log,
            clock = { 0 },
        )
        val channel = Channel(
            playlistId = playlist.id,
            name = "Channel",
            url = "https://provider.example/live/alice/secret/42.ts",
            logo = null,
            groupTitle = "Live",
            tvgId = "channel.epg",
            kind = ChannelKind.LIVE,
            seriesKey = null,
            season = null,
            episode = null,
            position = 0,
            xtreamStreamId = 42,
            catchupDays = 3,
        )

        assertEquals(
            "https://provider.example/timeshift/alice/secret/60/2024-03-31:02-30/42.ts",
            repository.catchupUrlFor(
                channel,
                startMs = kotlin.time.Instant.parse("2024-03-31T01:30:00Z").toEpochMilliseconds(),
                endMs = kotlin.time.Instant.parse("2024-03-31T02:30:00Z").toEpochMilliseconds(),
            ),
        )
    }

    private val provider = Playlist(
        id = 7,
        name = "Provider",
        url = null,
        xtreamBase = "https://provider.example",
        xtreamUser = "alice",
        xtreamPass = "secret",
    )

    private fun channel(streamId: Long, kind: Int = ChannelKind.LIVE) = Channel(
        playlistId = provider.id,
        name = "Channel $streamId",
        url = "https://provider.example/live/alice/secret/$streamId.ts",
        logo = null,
        groupTitle = "Live",
        tvgId = "channel.epg",
        kind = kind,
        seriesKey = null,
        season = null,
        episode = null,
        position = 0,
        xtreamStreamId = streamId,
    )

    /** A repository over [api] whose playlist row is read from [current] on every lookup. */
    private fun kotlinx.coroutines.test.TestScope.repository(
        api: XtreamApi,
        guide: List<Programme> = emptyList(),
        current: () -> Playlist = { provider },
    ): XtreamRepository {
        val storage = storage(provider, guide, HashMap(), current)
        val log = CoreLog { _, _ -> }
        return XtreamRepository(
            storage,
            api,
            EpgRepository(storage, ConditionalFetcher { _, _, _ -> error("not fetched") }),
            AccountRepository(api, log),
            log,
            clock = { currentTime },
        )
    }

    private fun epgJson(title: String) =
        """{"epg_listings":[{"title":"$title","start_timestamp":"100","stop_timestamp":"200"}]}"""

    @Test
    fun concurrent_vod_details_share_one_provider_request_per_movie() = runTest {
        val requests = mutableListOf<String>()
        val repository = repository(XtreamApi { url ->
            requests += url
            delay(1_000)
            """{"info":{"plot":"Plot ${url.substringAfter("vod_id=")}"}}"""
        })

        val results = (List(3) { channel(42, ChannelKind.MOVIE) } + channel(43, ChannelKind.MOVIE))
            .map { async { repository.vodMetadata(it) } }
            .awaitAll()

        assertEquals(listOf("Plot 42", "Plot 42", "Plot 42", "Plot 43"), results.map { it?.overview })
        assertEquals(1, requests.count { it.endsWith("vod_id=42") })
        assertEquals(1, requests.count { it.endsWith("vod_id=43") })
        // Another movie is independent work, not queued behind the first.
        assertEquals(1_000, currentTime)

        assertEquals("Plot 42", repository.vodMetadata(channel(42, ChannelKind.MOVIE))?.overview)
        assertEquals(2, requests.size, "a finished request is served from the metadata cache")
    }

    @Test
    fun cancelled_vod_caller_hands_the_request_to_a_waiting_one() = runTest {
        var requests = 0
        val repository = repository(XtreamApi {
            requests++
            delay(1_000)
            """{"info":{"plot":"Plot"}}"""
        })
        val movie = channel(42, ChannelKind.MOVIE)

        val first = async { repository.vodMetadata(movie) }
        val second = async { repository.vodMetadata(movie) }
        delay(500)
        first.cancel()

        assertEquals("Plot", second.await()?.overview)
        assertTrue(first.isCancelled)
        assertEquals(2, requests)
        assertEquals(1_500, currentTime)
    }

    @Test
    fun vod_failure_is_shared_and_not_cached() = runTest {
        var requests = 0
        val repository = repository(XtreamApi {
            requests++
            delay(1_000)
            throw java.io.IOException("provider down")
        })
        val movie = channel(42, ChannelKind.MOVIE)

        assertEquals(listOf(null, null), List(2) { async { repository.vodMetadata(movie) } }.awaitAll())
        assertEquals(1, requests)

        assertNull(repository.vodMetadata(movie))
        assertEquals(2, requests, "a transport failure stays retryable")
    }

    @Test
    fun caller_after_a_provider_edit_does_not_join_the_old_credentials_request() = runTest {
        var current = provider
        val requests = mutableListOf<String>()
        val repository = repository(XtreamApi { url ->
            requests += url
            val old = url.contains("username=alice")
            delay(if (old) 2_000 else 1_000)
            if (old) """{"info":{"plot":"Old"}}""" else """{"info":{"plot":"New"}}"""
        }, current = { current })
        val movie = channel(42, ChannelKind.MOVIE)

        val before = async { repository.vodMetadata(movie) }
        delay(500)
        current = provider.copy(xtreamUser = "bob")
        val after = async { repository.vodMetadata(movie) }
        awaitAll(before, after)

        assertEquals("New", repository.vodMetadata(movie)?.overview)
        assertEquals(2, requests.size)
        assertTrue(requests[0].contains("username=alice"))
        assertTrue(requests[1].contains("username=bob"))
    }

    @Test
    fun concurrent_guides_for_one_channel_share_one_panel_call() = runTest {
        val requests = mutableListOf<String>()
        val repository = repository(XtreamApi { url ->
            requests += url
            delay(1_000)
            epgJson("Programme ${url.substringAfter("stream_id=")}")
        })

        val guides = (List(3) { channel(42) } + channel(43))
            .map { async { repository.guideFor(it) } }
            .awaitAll()

        assertEquals(
            listOf("Programme 42", "Programme 42", "Programme 42", "Programme 43"),
            guides.map { it.single().title },
        )
        assertEquals(1, requests.count { it.endsWith("stream_id=42") })
        assertEquals(1, requests.count { it.endsWith("stream_id=43") })
        assertEquals(1_000, currentTime)

        repository.guideFor(channel(42))
        assertEquals(2, requests.size, "the shared result is stored in the guide cache")
    }

    @Test
    fun concurrent_slow_guides_share_one_timeout_and_backoff() = runTest {
        var requests = 0
        val fallback = Programme(
            playlistId = provider.id,
            tvgId = "channel.epg",
            title = "Stored guide",
            description = null,
            startMs = 0,
            endMs = Long.MAX_VALUE,
        )
        val repository = repository(XtreamApi {
            requests++
            delay(30_000)
            epgJson("Late")
        }, guide = listOf(fallback))

        val guides = List(3) { async { repository.guideFor(channel(42)) } }.awaitAll()

        assertEquals(List(3) { listOf("Stored guide") }, guides.map { guide -> guide.map { it.title } })
        assertEquals(1, requests)
        assertEquals(4_000, currentTime)
        repository.guideFor(channel(42))
        assertEquals(1, requests, "the shared timeout backs the panel off")
    }

    @Test
    fun cancelled_guide_caller_hands_the_panel_call_to_a_waiting_one() = runTest {
        var requests = 0
        val repository = repository(XtreamApi {
            requests++
            delay(1_000)
            epgJson("Programme")
        })

        val first = async { repository.guideFor(channel(42)) }
        val second = async { repository.guideFor(channel(42)) }
        delay(500)
        first.cancel()

        assertEquals(listOf("Programme"), second.await().map { it.title })
        assertEquals(2, requests)
        assertEquals(1_500, currentTime, "the replacement call has its own full timeout")
    }

    private fun storage(
        playlist: Playlist,
        guide: List<Programme>,
        metadata: MutableMap<String, Metadata> = HashMap(),
        current: () -> Playlist = { playlist },
    ): Storage {
        val playlists = proxy<PlaylistStore> { method, _ ->
            when (method) {
                "get" -> current()
                else -> error("Unexpected PlaylistStore call: $method")
            }
        }
        val epg = proxy<EpgStore> { method, _ ->
            when (method) {
                "guideSince" -> guide
                else -> error("Unexpected EpgStore call: $method")
            }
        }
        val metadataStore = proxy<MetadataStore> { method, arguments ->
            when (method) {
                "get" -> metadata[arguments[0] as String]
                "upsert" -> (arguments[0] as Metadata).let { metadata[it.cacheKey] = it; Unit }
                else -> error("Unexpected MetadataStore call: $method")
            }
        }
        return proxy { method, _ ->
            when (method) {
                "getPlaylists" -> playlists
                "getEpg" -> epg
                "getMetadata" -> metadataStore
                else -> error("Unexpected Storage call: $method")
            }
        }
    }

    private inline fun <reified T : Any> proxy(
        crossinline handler: (String, Array<out Any?>) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, arguments ->
        handler(method.name, arguments ?: emptyArray())
    } as T
}
