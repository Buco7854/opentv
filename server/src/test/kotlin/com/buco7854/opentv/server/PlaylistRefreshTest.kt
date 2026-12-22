package com.buco7854.opentv.server

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.buco7854.opentv.contract.FavoriteRequest
import com.buco7854.opentv.contract.PlaylistRefreshJobDto
import com.buco7854.opentv.contract.PlaylistRefreshJobStatus
import com.buco7854.opentv.core.epg.TextSource
import com.buco7854.opentv.core.log.CoreLog
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.model.Channel
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.model.GroupOverride
import com.buco7854.opentv.core.model.XtreamSeries
import com.buco7854.opentv.core.net.ConditionalFetch
import com.buco7854.opentv.core.net.ConditionalFetcher
import com.buco7854.opentv.core.net.TextBody
import com.buco7854.opentv.core.repo.AccountRepository
import com.buco7854.opentv.core.repo.EpgRepository
import com.buco7854.opentv.core.repo.PlaylistRepository
import com.buco7854.opentv.core.repo.XtreamRepository
import com.buco7854.opentv.core.storage.Storage
import com.buco7854.opentv.core.storage.ChannelStore
import com.buco7854.opentv.core.xtream.XtreamApi
import com.buco7854.opentv.serverdata.AuthMethod
import com.buco7854.opentv.serverdata.ClientKind
import com.buco7854.opentv.serverdata.UserRole
import com.buco7854.opentv.serverdata.UserStatus
import com.buco7854.opentv.serverdata.db.AuthSessionRow
import com.buco7854.opentv.serverdata.db.ContentIdentityRow
import com.buco7854.opentv.serverdata.db.DefaultPlaylistRow
import com.buco7854.opentv.serverdata.db.OpenTvServerDatabase
import com.buco7854.opentv.serverdata.db.UserPlaylistGrantRow
import com.buco7854.opentv.serverdata.db.UserRow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistRefreshTest {
    private val admin = Actor(
        userId = "admin",
        authSessionId = "session",
        username = "admin",
        displayName = "Admin",
        roles = setOf(UserRole.USER, UserRole.ADMIN),
        authMethod = AuthMethod.PASSWORD,
        clientKind = ClientKind.BROWSER,
    )

    private val playlistLines = listOf(
        "#EXTM3U",
        "#EXTINF:-1 tvg-id=\"one\" group-title=\"Live\",Channel One",
        "https://provider.example/live/u/p/1.ts",
        "#EXTINF:-1 tvg-id=\"two\" group-title=\"Live\",Channel Two",
        "https://provider.example/live/u/p/2.ts",
    )

    @Test
    fun `a page and its content identities belong to one catalog generation`() {
        val rowsRead = CompletableDeferred<Unit>()
        val releasePage = CompletableDeferred<Unit>()
        withService(wrapStorage = { original ->
            object : Storage by original {
                override val channels = object : ChannelStore by original.channels {
                    override suspend fun pageInGroup(playlistId: Long, kind: Int, group: String, filter: String, limit: Int, offset: Int) =
                        original.channels.pageInGroup(playlistId, kind, group, filter, limit, offset).also {
                            rowsRead.complete(Unit)
                            releasePage.await()
                        }
                }
            }
        }) { fixture ->
            val id = fixture.storage.playlists.insert(Playlist(name = "Library", url = "https://provider.example/playlist.m3u"))
            fixture.service.refresh(admin, id, force = true)
            withContext(Dispatchers.IO) {
                val page = async { fixture.service.channels(admin, id, ChannelKind.LIVE, "Live", ListingRequest(0, 50)) }
                try {
                    withTimeout(5_000) { rowsRead.await() }
                    val enteredRefresh = CompletableDeferred<Unit>()
                    val refresh = async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.content.refreshPlaylist(id) {
                            enteredRefresh.complete(Unit)
                            false
                        }
                    }
                    assertFalse(enteredRefresh.isCompleted, "refresh cannot enter between a page read and identity binding")
                    releasePage.complete(Unit)
                    assertEquals(2, withTimeout(5_000) { page.await() }.total)
                    refresh.await()
                    assertTrue(enteredRefresh.isCompleted)
                } finally {
                    releasePage.complete(Unit)
                }
            }
        }
    }

    @Test
    fun `cold browse and favorites reads do not wait for the database writer`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(Playlist(name = "Library", url = null))
        fixture.storage.channels.insertAll(listOf(Channel(
            playlistId = id, name = "A movie", url = "https://provider.example/movie.mp4",
            logo = null, groupTitle = "Cinema", tvgId = null, kind = ChannelKind.MOVIE,
            seriesKey = null, season = null, episode = null, position = 0,
        )))
        fixture.content.reconcilePlaylist(id)
        fixture.service.addFavorite(admin, id, FavoriteRequest(fixture.userDatabase.content().forPlaylist(id).single().contentId))
        withContext(Dispatchers.IO) {
            val acquired = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val writer = async {
                fixture.userDatabase.useWriterConnection { connection ->
                    connection.immediateTransaction {
                        acquired.complete(Unit)
                        release.await()
                    }
                }
            }
            try {
                withTimeout(5_000) { acquired.await() }
                withTimeout(2_000) {
                    assertEquals(1, fixture.service.detail(admin, id).movieCount)
                    assertEquals(1, fixture.service.groups(admin, id, ChannelKind.MOVIE).size)
                    assertEquals(1, fixture.service.channels(admin, id, ChannelKind.MOVIE, "Cinema", ListingRequest(0, 50)).total)
                    assertEquals(1, fixture.service.resolvedFavorites(admin, id).movies.size)
                }
                assertFalse(writer.isCompleted, "read requests must finish while the writer remains held")
            } finally {
                release.complete(Unit)
                writer.await()
            }
        }
    }

    @Test
    fun `series counts categories and favorites stay readable during a catalog swap`() = withService { fixture ->
        val busy = fixture.storage.playlists.insert(Playlist(name = "Refreshing", url = null))
        val saved = fixture.storage.playlists.insert(Playlist(name = "Saved", url = null))
        seedChannels(fixture.storage, saved)
        fixture.content.reconcilePlaylist(saved)
        val favorite = fixture.userDatabase.content().forPlaylist(saved).first().contentId
        fixture.service.addFavorite(admin, saved, FavoriteRequest(favorite))
        fixture.storage.channels.insertAll(listOf(Channel(
            playlistId = busy, name = "Pilot", url = "https://provider.example/pilot.mp4",
            logo = null, groupTitle = "Drama", tvgId = null, kind = ChannelKind.SERIES,
            seriesKey = "Show", season = 1, episode = 1, position = 0,
        )))
        seedChannels(fixture.storage, busy)
        fixture.content.reconcilePlaylist(busy)
        val active = fixture.userDatabase.content().forPlaylist(busy).first { it.kind == ChannelKind.LIVE }.contentId
        fixture.service.addFavorite(admin, busy, FavoriteRequest(active))
        withContext(Dispatchers.IO) {
            val acquired = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val refresh = async {
                fixture.content.refreshPlaylist(busy) {
                    fixture.userDatabase.useWriterConnection { connection ->
                        connection.immediateTransaction {
                            fixture.userDatabase.channelDao().deleteForPlaylist(busy)
                            acquired.complete(Unit)
                            release.await()
                        }
                    }
                    true
                }
            }
            try {
                withTimeout(5_000) { acquired.await() }
                withTimeout(2_000) {
                    assertEquals(1, fixture.service.detail(admin, busy).seriesCount)
                    assertEquals("Drama", fixture.service.groups(admin, busy, ChannelKind.SERIES).single().groupTitle)
                    assertEquals(setOf(favorite, active), fixture.service.resolvedFavorites(admin).live.map { it.contentId }.toSet())
                    assertEquals(active, fixture.service.resolvedFavorites(admin, busy).live.single().contentId)
                }
                assertFalse(refresh.isCompleted)
            } finally {
                release.complete(Unit)
                refresh.await()
            }
            assertEquals(0, fixture.service.detail(admin, busy).seriesCount)
            assertEquals(favorite, fixture.service.resolvedFavorites(admin).live.single().contentId)
        }
    }

    @Test
    fun `readers see the old version between replacement and identity publication`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(Playlist(name = "Saved", url = null))
        seedChannels(fixture.storage, id)
        fixture.content.reconcilePlaylist(id)
        val favorite = fixture.userDatabase.content().forPlaylist(id).first().contentId
        val oldChannel = fixture.content.requireChannel(favorite).second
        fixture.service.addFavorite(admin, id, FavoriteRequest(favorite))
        withContext(Dispatchers.IO) {
            val committed = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val refresh = async {
                fixture.content.refreshPlaylist(id) {
                    fixture.storage.channels.replaceKinds(id, listOf(ChannelKind.LIVE),
                        listOf(oldChannel.copy(id = 0, name = "Replacement")))
                    committed.complete(Unit)
                    release.await()
                    true
                }
            }
            try {
                withTimeout(5_000) { committed.await() }
                withTimeout(2_000) {
                    assertEquals(2, fixture.service.detail(admin, id).liveCount)
                    assertEquals(oldChannel.name, fixture.service.resolvedFavorites(admin).live.single().name)
                    assertEquals(oldChannel, fixture.content.requireChannel(favorite).second)
                    val page = fixture.service.channels(admin, id, ChannelKind.LIVE, "Live", ListingRequest(0, 50))
                    assertEquals(2, page.total)
                    assertEquals(favorite, fixture.service.search(admin, id, oldChannel.name).live.single().contentId)
                    assertTrue(fixture.service.search(admin, id, "Replacement").live.isEmpty())
                }
                assertFalse(refresh.isCompleted)
                release.complete(Unit)
                refresh.await()
                assertEquals("Replacement", fixture.content.requireChannel(favorite).second.name)
                assertEquals("Replacement", fixture.service.resolvedFavorites(admin).live.single().name)
                assertEquals(1, fixture.service.detail(admin, id).liveCount)
            } finally {
                release.complete(Unit)
                refresh.await()
            }
        }
    }

    @Test
    fun concurrentCatalogPublication() {
        repeat(System.getenv("OPENTV_PUBLICATION_REPEATS")?.toIntOrNull() ?: 1) { publicationRound() }
    }

    private fun publicationRound() = withService { fixture ->
        val size = System.getenv("OPENTV_PUBLICATION_ROWS")?.toIntOrNull() ?: 600
        val id = fixture.storage.playlists.insert(Playlist(name = "Scale", url = null))
        val sessions = fixture.userDatabase.sessions()
        sessions.insert(AuthSessionRow(
            "reading", "admin", byteArrayOf(1), "", AuthMethod.PASSWORD, ClientKind.BROWSER,
            "family", 1, null, null, null, 0, 0, Long.MAX_VALUE, Long.MAX_VALUE, null,
        ))
        fun rows(prefix: String) = List(size) { index ->
                Channel(playlistId = id, name = "$prefix $index", url = "https://p.example/$index",
                    logo = null, groupTitle = "Live", tvgId = null, kind = ChannelKind.LIVE,
                    seriesKey = null, season = null, episode = null, position = index)
            }
        withContext(Dispatchers.IO) {
            fixture.storage.channels.replaceKinds(id, listOf(ChannelKind.LIVE), rows("Before"))
            fixture.content.reconcilePlaylist(id)
            val service = fixture.service
            val page = ListingRequest(0, 20)
            val first = service.channels(admin, id, ChannelKind.LIVE, "Live", page).items.first()
            service.addFavorite(admin, id, FavoriteRequest(first.contentId))
            val started = System.nanoTime()
            val refresh = async {
                val changed = rows("After")
                fixture.content.refreshPlaylist(id) {
                    fixture.storage.channels.refreshKinds(id, listOf(ChannelKind.LIVE), changed)
                }
            }
            val writes = async {
                val times = mutableListOf<Long>()
                do {
                    val start = System.nanoTime()
                    assertEquals(1, sessions.touch("reading", start, Long.MAX_VALUE))
                    times += (System.nanoTime() - start) / 1_000_000
                    delay(30)
                } while (refresh.isActive)
                times
            }
            val times = mutableListOf<Long>()
            do {
                val start = System.nanoTime()
                val items = service.channels(admin, id, ChannelKind.LIVE, "Live", page)
                assertEquals(size, items.total)
                assertEquals(1, items.items.map { it.name.substringBefore(" ") }.distinct().size)
                assertTrue(service.search(admin, id, "Before").live.all { it.name.startsWith("Before") })
                assertEquals(first.contentId, service.resolvedFavorites(admin).live.single().contentId)
                assertEquals(first.contentId, fixture.content.requireChannel(first.contentId).first.contentId)
                times += (System.nanoTime() - start) / 1_000_000
                delay(10)
            } while (refresh.isActive)
            refresh.await()
            val elapsed = (System.nanoTime() - started) / 1_000_000
            val touches = writes.await()
            assertEquals("After 0", fixture.content.requireChannel(first.contentId).second.name)
            println("PUBLICATION rows=$size elapsedMs=$elapsed reads=${times.size} " +
                "p95Ms=${times.sorted()[times.size * 95 / 100]} maxMs=${times.max()} " +
                "touches=${touches.size} touchMaxMs=${touches.max()}")
        }
    }

    @Test
    fun `slow episode fetch owns no catalog gate and does not queue another series`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(Playlist(
            name = "Panel", url = null, xtreamBase = "https://provider.example", xtreamUser = "u", xtreamPass = "p",
        ))
        fixture.storage.xtreamSeries.insertAll(listOf(66L, 67L).map { seriesId -> XtreamSeries(
            playlistId = id, seriesId = seriesId, name = "Show $seriesId", categoryName = "Drama",
            cover = null, plot = null, castNames = null, genre = null, rating = null,
        ) })
        fixture.content.reconcilePlaylist(id)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.panel = { url ->
            if (url.contains("series_id=66")) {
                started.complete(Unit)
                release.await()
            }
            """{"episodes":{"1":[{"id":"900","title":"Episode one","container_extension":"mp4","season":1,"episode_num":1}]}}"""
        }
        withContext(Dispatchers.IO) {
            val slow = async { fixture.service.xtreamSeriesDetail(admin, id, 66) }
            try {
                withTimeout(5_000) { started.await() }
                withTimeout(2_000) {
                    assertEquals("Show 66", fixture.service.xtreamSeriesSummary(admin, id, 66).name)
                    fixture.content.mutatePlaylist(id) { Unit }
                    assertEquals(1, fixture.service.xtreamSeriesDetail(admin, id, 67).episodes.size)
                    assertEquals(2, fixture.service.xtreamSeries(admin, id, "Drama", ListingRequest(0, 50)).total)
                    fixture.service.resolvedFavorites(admin, id)
                }
                assertFalse(slow.isCompleted)
            } finally {
                release.complete(Unit)
            }
            assertEquals(1, slow.await().episodes.size)
        }
    }

    @Test
    fun `a blank M3U response keeps the published catalog and validators`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(Playlist(name = "Provider", url = "https://provider.example/live"))
        seedChannels(fixture.storage, id)
        val before = fixture.storage.playlists.get(id)!!.copy(etag = "known", channelCount = 2)
        fixture.storage.playlists.update(before)
        fixture.body = listOf("#EXTM3U")
        fixture.responseEtag = "bad"
        kotlin.test.assertFailsWith<IllegalStateException> { fixture.service.refresh(admin, id, force = true) }
        assertTrue(fixture.service.refreshState(admin, id).failed)
        assertEquals(before, fixture.storage.playlists.get(id))
        assertEquals(2, fixture.service.detail(admin, id).liveCount)
    }

    @Test
    fun `a refresh that did no work does not reconcile the catalog`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(
            Playlist(name = "Provider", url = "https://provider.example/playlist.m3u"),
        )

        fixture.service.refresh(admin, id, force = false)

        val reconciled = fixture.userDatabase.content().forPlaylist(id)
        assertEquals(2, reconciled.size)
        assertTrue(reconciled.all { it.lastSeenAtMs == fixture.now })
        assertEquals(1, fixture.fetches)

        fixture.now += 60_000
        fixture.service.refresh(admin, id, force = false)

        assertEquals(1, fixture.fetches)
        assertEquals(
            reconciled.map { it.contentId to it.lastSeenAtMs }.toSet(),
            fixture.userDatabase.content().forPlaylist(id)
                .map { it.contentId to it.lastSeenAtMs }.toSet(),
        )
    }

    @Test
    fun `a long refresh exposes an observable job until its typed result is ready`() =
        withService { fixture ->
            val id = fixture.storage.playlists.insert(
                Playlist(name = "Provider", url = "https://provider.example/playlist.m3u"),
            )

            val started = fixture.service.startRefresh(admin, id, force = true)
            assertEquals(PlaylistRefreshJobStatus.QUEUED, started.status)

            val finished = withContext(Dispatchers.IO) {
                withTimeout(5_000) {
                    var current: PlaylistRefreshJobDto
                    do {
                        delay(10)
                        current = fixture.service.refreshStatus(admin, id, started.id)
                    } while (
                        current.status == PlaylistRefreshJobStatus.QUEUED ||
                        current.status == PlaylistRefreshJobStatus.RUNNING
                    )
                    current
                }
            }

            assertEquals(PlaylistRefreshJobStatus.SUCCEEDED, finished.status)
            assertTrue(requireNotNull(finished.result).catalogChanged)
            assertEquals(2, finished.result?.playlist?.channelCount)
        }

    @Test
    fun `provider failure fails the job without holding catalog access`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(
            Playlist(name = "Provider", url = "https://provider.example/failing.m3u"),
        )
        fixture.fetchFailure = true
        val started = fixture.service.startRefresh(admin, id, force = true)
        val finished = withContext(Dispatchers.IO) {
            withTimeout(5_000) {
                var current: PlaylistRefreshJobDto
                do {
                    delay(10)
                    current = fixture.service.refreshStatus(admin, id, started.id)
                } while (current.status == PlaylistRefreshJobStatus.QUEUED ||
                    current.status == PlaylistRefreshJobStatus.RUNNING)
                current
            }
        }
        assertEquals(PlaylistRefreshJobStatus.FAILED, finished.status)
        withContext(Dispatchers.IO) {
            withTimeout(5_000) { fixture.content.withStablePlaylist(id) { fixture.storage.playlists.get(id) } }
        }
    }

    @Test
    fun `the repository reports whether it rewrote the catalog`() = withService { fixture ->
        val ingested = fixture.storage.playlists.insert(
            Playlist(name = "Provider", url = "https://provider.example/playlist.m3u"),
        )

        assertTrue(fixture.playlists.refresh(ingested))
        assertFalse(fixture.playlists.refresh(ingested))

        val unchanged = fixture.storage.playlists.insert(
            Playlist(name = "Unchanged", url = "https://provider.example/unchanged.m3u"),
        )
        fixture.body = null
        assertFalse(fixture.playlists.refresh(unchanged))
        assertEquals(2, fixture.fetches)

        val imported = fixture.storage.playlists.insert(Playlist(name = "File", url = null))
        assertFalse(fixture.playlists.refresh(imported, force = true))
        assertFalse(fixture.playlists.refresh(playlistId = -1, force = true))
        assertEquals(2, fixture.fetches)
    }

    @Test
    fun `refreshing one playlist does not wait on another playlist's in-flight refresh`() =
        withService { fixture ->
            // Room's suspending calls run on real threads regardless of the test dispatcher,
            // so this section needs real time (like the job-polling test above) rather than
            // the virtual clock `runTest` otherwise uses.
            withContext(Dispatchers.IO) {
                val slowUrl = "https://provider.example/slow.m3u"
                val fastUrl = "https://provider.example/fast.m3u"
                val slowId = fixture.storage.playlists.insert(Playlist(name = "Slow", url = slowUrl))
                val fastId = fixture.storage.playlists.insert(Playlist(name = "Fast", url = fastUrl))

                fixture.gateUrl = slowUrl
                fixture.gate = CompletableDeferred()

                val slowRefresh = async { fixture.playlists.refresh(slowId) }
                // Wait for the slow refresh to actually enter its (now blocked) fetch.
                withTimeout(5_000) {
                    while (fixture.fetches == 0) delay(10)
                }

                // A single global lock would make this wait behind the slow playlist above.
                val fastResult = withTimeout(5_000) { fixture.playlists.refresh(fastId) }

                assertTrue(fastResult)
                assertFalse(slowRefresh.isCompleted)

                fixture.gate?.complete(Unit)
                assertTrue(withTimeout(5_000) { slowRefresh.await() })
            }
        }

    @Test
    fun `readers stay available while a same-playlist provider fetch is blocked`() = withService { fixture ->
        withContext(Dispatchers.IO) {
            val url = "https://provider.example/slow.m3u"
            val id = fixture.storage.playlists.insert(Playlist(name = "Slow", url = url))
            seedChannels(fixture.storage, id)
            fixture.gateUrl = url
            fixture.gate = CompletableDeferred()
            val refresh = async { fixture.service.refresh(admin, id, force = false) }
            withTimeout(5_000) { while (fixture.fetches < 1) delay(10) }

            val rows = withTimeout(5_000) {
                fixture.content.withStablePlaylist(id) {
                    fixture.storage.channels.pageInGroup(id, 0, "Live", "", 50, 0)
                }
            }
            assertEquals(2, rows.total)
            assertFalse(refresh.isCompleted)
            fixture.gate!!.complete(Unit)
            assertTrue(withTimeout(5_000) { refresh.await().catalogChanged })
        }
    }

    @Test
    fun `url update and blocked background refresh do not deadlock or apply stale rows`() = withService { fixture ->
        withContext(Dispatchers.IO) {
            val oldUrl = "https://provider.example/old.m3u"
            val newUrl = "https://provider.example/new.m3u"
            val id = fixture.storage.playlists.insert(Playlist(name = "Provider", url = oldUrl))
            fixture.bodies[oldUrl] = playlistLines
            fixture.bodies[newUrl] = listOf("#EXTM3U", "#EXTINF:-1 group-title=\"Live\",New Channel", "https://provider.example/new.ts")
            fixture.gateUrl = oldUrl
            fixture.gate = CompletableDeferred()
            val background = async { fixture.service.refresh(admin, id, force = false) }
            withTimeout(5_000) { while (fixture.fetches == 0) delay(10) }
            val updateEnteredGate = CompletableDeferred<Unit>()
            val update = async {
                fixture.content.updatePlaylist(id) {
                    updateEnteredGate.complete(Unit)
                    fixture.playlists.updateUrl(id, "Provider", newUrl, null)
                }
            }
            withTimeout(5_000) { updateEnteredGate.await() }
            fixture.gate!!.complete(Unit)
            withTimeout(10_000) {
                update.await()
                assertFalse(background.await().catalogChanged)
            }
            assertEquals(newUrl, fixture.storage.playlists.get(id)?.url)
            assertEquals("New Channel", fixture.storage.channels.pageInGroup(id, 0, "Live", "", 50, 0).items.single().name)
        }
    }

    @Test
    fun `prepared M3U keeps old catalog and validators until successful swap`() = withService { fixture ->
        val url = "https://provider.example/playlist.m3u"
        val id = fixture.storage.playlists.insert(Playlist(name = "Provider", url = url, etag = "old"))
        seedChannels(fixture.storage, id)
        fixture.bodies[url] = listOf("#EXTM3U", "#EXTINF:-1 group-title=\"Live\",Replacement", "https://provider.example/replacement.ts")
        fixture.responseEtag = "new"
        val prepared = fixture.playlists.prepareRefresh(id)!!
        assertEquals(2, fixture.storage.channels.pageInGroup(id, 0, "Live", "", 50, 0).total)
        assertEquals("old", fixture.storage.playlists.get(id)?.etag)
        assertEquals(0, fixture.storage.playlists.get(id)?.lastRefreshedMs)
        assertTrue(fixture.playlists.applyRefresh(prepared))
        assertEquals("new", fixture.storage.playlists.get(id)?.etag)
        assertEquals("Replacement", fixture.storage.channels.pageInGroup(id, 0, "Live", "", 50, 0).items.single().name)
    }

    @Test
    fun `apply rejects a changed source without publishing validators or channels`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(
            Playlist(name = "Provider", url = "https://provider.example/old.m3u", etag = "old"),
        )
        seedChannels(fixture.storage, id)
        fixture.responseEtag = "new"
        val prepared = fixture.playlists.prepareRefresh(id)!!
        fixture.storage.playlists.update(
            fixture.storage.playlists.get(id)!!.copy(url = "https://provider.example/new.m3u"),
        )
        assertFalse(fixture.playlists.applyRefresh(prepared))
        assertEquals("old", fixture.storage.playlists.get(id)?.etag)
        assertEquals(0, fixture.storage.playlists.get(id)?.lastRefreshedMs)
        assertEquals(2, fixture.storage.channels.pageInGroup(id, ChannelKind.LIVE, "Live", "", 50, 0).total)
    }

    @Test
    fun `M3U apply reads category corrections made after preparation`() = withService { fixture ->
        val id = fixture.storage.playlists.insert(
            Playlist(name = "Provider", url = "https://provider.example/playlist.m3u"),
        )
        val prepared = fixture.playlists.prepareRefresh(id)!!
        fixture.storage.groupOverrides.upsert(GroupOverride(id, "Live", ChannelKind.MOVIE))
        assertTrue(fixture.playlists.applyRefresh(prepared))
        assertEquals(2, fixture.storage.channels.pageInGroup(id, ChannelKind.MOVIE, "Live", "", 50, 0).total)
    }

    private suspend fun seedChannels(storage: Storage, playlistId: Long) {
        storage.channels.replaceKinds(playlistId, listOf(ChannelKind.LIVE), listOf("One", "Two").mapIndexed { index, name ->
            Channel(playlistId = playlistId, name = name, url = "https://provider.example/$index.ts",
                logo = null, groupTitle = "Live", tvgId = null, kind = ChannelKind.LIVE,
                seriesKey = null, season = null, episode = null, position = index)
        })
    }

    @Test
    fun `deleting a playlist cascades its authorization and identity state`() =
        withService { fixture ->
            val playlistId = fixture.storage.playlists.insert(
                Playlist(name = "Provider", url = null),
            )
            fixture.userDatabase.users().insert(
                UserRow(
                    "viewer",
                    "viewer",
                    "viewer",
                    "Viewer",
                    UserStatus.ACTIVE,
                    UserRole.USER,
                    false,
                    fixture.now,
                    fixture.now,
                    null,
                ),
            )
            fixture.userDatabase.grants().addDefault(DefaultPlaylistRow(playlistId))
            fixture.userDatabase.grants().grant(
                UserPlaylistGrantRow("viewer", playlistId, fixture.now),
            )
            fixture.userDatabase.content().insert(
                ContentIdentityRow(
                    "old-content",
                    playlistId,
                    0,
                    "old-fingerprint",
                    null,
                    fixture.now,
                    false,
                ),
            )
            fixture.service.delete(admin, playlistId)

            assertEquals(null, fixture.storage.playlists.get(playlistId))
            assertTrue(fixture.userDatabase.grants().defaults().isEmpty())
            assertTrue(fixture.userDatabase.grants().forUser("viewer").isEmpty())
            assertTrue(fixture.userDatabase.content().forPlaylist(playlistId).isEmpty())
            assertTrue(fixture.userDatabase.maintenance().pendingPlaylistDeletions().isEmpty())
        }

    private class Fixture(
        val storage: Storage,
        val userDatabase: OpenTvServerDatabase,
        val playlists: PlaylistRepository,
        val service: PlaylistApplicationService,
        val content: ContentIdentityService,
        val auth: AuthService,
    ) {
        var now = 1_000L
        var fetches = 0
        var body: List<String>? = null
        val bodies = mutableMapOf<String, List<String>>()
        var responseEtag: String? = null
        var fetchFailure = false
        var panel: suspend (String) -> String = { error("no panel in this test") }

        /** Lets a test block one URL's fetch mid-flight while another proceeds. */
        var gateUrl: String? = null
        var gate: CompletableDeferred<Unit>? = null
    }

    private fun withService(
        wrapStorage: (Storage) -> Storage = { it },
        block: suspend (Fixture) -> Unit,
    ) = runTest {
        val persistence = ServerTestPersistence("playlist-refresh")
        val dir = persistence.directory
        val storage = wrapStorage(persistence.storage)
        val userDatabase = persistence.database
        try {
            userDatabase.users().insert(
                UserRow(
                    "admin",
                    "admin",
                    "admin",
                    "Admin",
                    UserStatus.ACTIVE,
                    UserRole.ADMIN,
                    false,
                    1_000L,
                    1_000L,
                    null,
                ),
            )
            lateinit var fixture: Fixture
            val fetcher = ConditionalFetcher { url, _, _ ->
                fixture.fetches++
                if (fixture.fetchFailure) throw IOException("provider fetch failed")
                if (url == fixture.gateUrl) fixture.gate?.await()
                val lines = fixture.bodies[url] ?: fixture.body ?: return@ConditionalFetcher ConditionalFetch.NotModified
                ConditionalFetch.Success(LineBody(lines), etag = fixture.responseEtag, lastModified = null)
            }
            val log = CoreLog { _, _ -> }
            val xtreamApi = XtreamApi { url -> fixture.panel(url) }
            val account = AccountRepository(xtreamApi, log)
            val playlists = PlaylistRepository(storage, xtreamApi, fetcher, log, account)
            val epg = EpgRepository(storage, fetcher)
            val content = ContentIdentityService(userDatabase, storage) { fixture.now }
            val config = authConfig()
            val auth = AuthService(userDatabase, config, dir)
            val settings = ServerSettings(dir, pageSize = 50)
            val downloads = DownloadManager(
                userDatabase,
                ServerHttp(),
                settings,
                dir,
                ProviderConnections(),
                connectionLimit = { Int.MAX_VALUE },
            )
            persistence.closeBeforeDatabase(downloads::close)
            val createdService = PlaylistApplicationService(
                storage,
                playlists,
                epg,
                XtreamRepository(storage, xtreamApi, epg, account, log),
                account,
                StreamCipher(settings.streamKey),
                auth,
                content,
                UserActivityService(userDatabase, auth, content),
                userDatabase,
                downloads,
            )
            persistence.closeBeforeDatabase(createdService::close)
            fixture = Fixture(storage, userDatabase, playlists, createdService, content, auth)
            fixture.body = playlistLines
            block(fixture)
        } finally {
            persistence.close()
        }
    }

    private fun authConfig() = AuthConfig(
        publicUrl = URI("https://tv.example.com"),
        passwordEnabled = true,
        encryptionKey = ByteArray(32) { it.toByte() },
        initialAdmin = null,
        mfaRequiredRoles = emptySet(),
        oidc = null,
        secureCookies = true,
        webAuthnRpId = "tv.example.com",
        webAuthnOrigin = "https://tv.example.com",
        sessionIdleMs = 24 * 60 * 60_000L,
        sessionAbsoluteMs = 30L * 24 * 60 * 60_000L,
    )

    private class LineBody(private val lines: List<String>) : TextBody {
        override suspend fun <T> readLines(block: suspend (Sequence<String>) -> T): T =
            block(lines.asSequence())

        override suspend fun <T> readChars(block: suspend (TextSource) -> T): T =
            error("not used")

        override fun close() = Unit
    }
}
