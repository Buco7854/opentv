package com.buco7854.opentv.server

import com.buco7854.opentv.contract.PlaylistEpgRefreshStatus
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.repo.RefreshBackoff
import com.buco7854.opentv.core.repo.RefreshSchedule
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistRefreshSchedulerTest {
    private val ok = RefreshOutcome(false, PlaylistEpgRefreshStatus.SUCCEEDED)

    private fun coordinator(
        backoff: RefreshBackoff = RefreshBackoff(),
        execute: suspend (RefreshRequest) -> RefreshOutcome,
    ) = PlaylistRefreshCoordinator(backoff, ServerClock.SYSTEM, execute)

    @Test
    fun `an equivalent request joins the refresh already running for that playlist`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        coordinator { runs.incrementAndGet(); release.await(); ok }.use { refreshes ->
            val manual = RefreshRequest(1, catalog = true, guide = true)
            val first = refreshes.submit(manual)
            val joined = refreshes.submit(RefreshRequest(1, catalog = false, guide = true, scheduled = true))
            assertTrue(first === joined)
            assertTrue(refreshes.isRunning(1))
            release.complete(Unit)
            first.await()
            assertEquals(1, runs.get())
            assertFalse(refreshes.isRunning(1))
        }
    }

    @Test
    fun `heavy refreshes of different sources never overlap`() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        coordinator {
            peak.accumulateAndGet(active.incrementAndGet()) { a, b -> maxOf(a, b) }
            delay(20)
            active.decrementAndGet()
            ok
        }.use { refreshes ->
            (1L..4L).map { refreshes.submit(RefreshRequest(it, catalog = true, guide = true)) }
                .forEach { it.await() }
            assertEquals(1, peak.get())
        }
    }

    @Test
    fun `a caller that leaves does not cancel the shared refresh`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        coordinator {
            entered.complete(Unit)
            release.await()
            finished.complete(Unit)
            ok
        }.use { refreshes ->
            val caller = async(Dispatchers.IO) { refreshes.run(RefreshRequest(1, true, true)) }
            withTimeout(5_000) { entered.await() }
            caller.cancel()
            release.complete(Unit)
            withTimeout(5_000) { finished.await() }
        }
    }

    @Test
    fun `failures are recorded with backoff and cleared by the next success`() = runBlocking {
        val backoff = RefreshBackoff()
        var fail = true
        coordinator(backoff) { if (fail) throw IOException("provider down") else ok }.use { refreshes ->
            assertFailsWith<IOException> { refreshes.run(RefreshRequest(1, true, true)) }
            assertTrue(refreshes.lastFailed(1))
            assertTrue(backoff.eligibleAt(1) > System.currentTimeMillis())

            fail = false
            refreshes.run(RefreshRequest(1, true, true, force = true))
            assertFalse(refreshes.lastFailed(1))
            assertEquals(0L, backoff.eligibleAt(1))
        }
    }

    @Test
    fun `a failed guide marks the refresh failed without aborting it`() = runBlocking {
        coordinator { RefreshOutcome(true, PlaylistEpgRefreshStatus.FAILED, partialFailure = true) }
            .use { refreshes ->
                assertTrue(refreshes.run(RefreshRequest(1, true, true)).catalogChanged)
                assertTrue(refreshes.lastFailed(1))
            }
    }

    @Test
    fun `authority is checked at the front of the queue and a refusal is not a source failure`() = runBlocking {
        val runs = AtomicInteger()
        coordinator { runs.incrementAndGet(); ok }.use { refreshes ->
            assertFailsWith<ForbiddenApiException> {
                refreshes.run(RefreshRequest(1, true, true)) { throw ForbiddenApiException() }
            }
            assertEquals(0, runs.get())
            assertFalse(refreshes.lastFailed(1))
        }
    }

    @Test
    fun `due parts follow each schedule and source`() = withScheduler { fixture ->
        val now = System.currentTimeMillis()
        val remote = fixture.insert(Playlist(name = "Remote", url = "https://p.example/a.m3u", lastRefreshedMs = now, epgUrl = "https://p.example/guide.xml"))
        val file = fixture.insert(Playlist(name = "File", url = null, epgUrl = "https://p.example/guide.xml"))
        val off = fixture.insert(Playlist(name = "Off", url = "https://p.example/b.m3u"))
        fixture.schedules.setRefreshSchedule(off, RefreshSchedule(intervalHours = 0, guideIntervalHours = 0))

        val ran = fixture.scheduler.tick().associateBy { it.playlistId }

        // Catalog fresh, guide never loaded: guide only. File imports refresh their guide.
        assertEquals(RefreshRequest(remote, catalog = false, guide = true, scheduled = true), ran[remote])
        assertEquals(RefreshRequest(file, catalog = false, guide = true, scheduled = true), ran[file])
        assertFalse(off in ran)
        assertEquals(ran.values.toSet(), fixture.executed.toSet())
    }

    @Test
    fun `due work yields to playback for a bounded time`() = withScheduler(maxDeferMs = 1_000) { fixture ->
        fixture.insert(Playlist(name = "Remote", url = "https://p.example/a.m3u"))
        fixture.busy = true
        assertTrue(fixture.scheduler.tick().isEmpty())
        fixture.now += 999
        assertTrue(fixture.scheduler.tick().isEmpty())
        fixture.now += 1
        assertEquals(1, fixture.scheduler.tick().size, "a busy server still gets maintained")
    }

    @Test
    fun `a failing source waits for its backoff`() = withScheduler { fixture ->
        val id = fixture.insert(Playlist(name = "Remote", url = "https://p.example/a.m3u"))
        fixture.failing = true
        assertEquals(1, fixture.scheduler.tick().size)
        assertTrue(fixture.scheduler.tick().isEmpty())
        assertTrue(fixture.backoff.eligibleAt(id) > fixture.now)
    }

    @Test
    fun `provider timeout backs off one source and maintenance continues`() = withScheduler { fixture ->
        repeat(2) { fixture.insert(Playlist(name = "Source $it", url = "https://p.example/$it.m3u")) }
        fixture.beforeRefresh = { if (fixture.executed.size == 1) withTimeout(1) { delay(1000) } }

        val ran = fixture.scheduler.tick()
        assertEquals(2, ran.size)
        assertTrue(fixture.backoff.eligibleAt(ran.first().playlistId) > fixture.now)
        assertEquals(0L, fixture.backoff.eligibleAt(ran.last().playlistId))
    }

    @Test
    fun `a schedule disabled during a previous refresh is skipped`() = withScheduler { fixture ->
        val ids = List(2) { fixture.insert(Playlist(name = "Source $it", url = "https://p.example/$it.m3u")) }
        fixture.beforeRefresh = {
            ids.forEach { fixture.schedules.setRefreshSchedule(it, RefreshSchedule(0, 0)) }
        }
        assertEquals(1, fixture.scheduler.tick().size)
        assertEquals(1, fixture.executed.size)
    }

    @Test
    fun `closing stops the background loop`() = withScheduler(tickMs = 10) { fixture ->
        // The fake refresh never advances lastRefreshedMs, so every pass finds it due.
        fixture.insert(Playlist(name = "Remote", url = "https://p.example/a.m3u"))
        fixture.scheduler.start()
        withTimeout(5_000) { while (fixture.executed.isEmpty()) delay(5) }
        fixture.scheduler.close()
        val count = fixture.executed.size
        delay(100)
        assertEquals(count, fixture.executed.size)
    }

    @Test
    fun `schedules persist outside the catalog and reject unsupported values`() {
        val dir = Files.createTempDirectory("refresh-schedule")
        ServerSettings(dir, pageSize = 50).setRefreshSchedule(7, validRefreshSchedule(24, 6, 3))
        val reloaded = ServerSettings(dir, pageSize = 50)
        assertEquals(RefreshSchedule(24, 6, 3), reloaded.refreshSchedule(7))
        assertEquals(RefreshSchedule(), reloaded.refreshSchedule(8))
        reloaded.removeRefreshSchedule(7)
        assertEquals(RefreshSchedule(), ServerSettings(dir, pageSize = 50).refreshSchedule(7))

        assertFailsWith<IllegalArgumentException> { validRefreshSchedule(3, 12, 4) }
        assertFailsWith<IllegalArgumentException> { validRefreshSchedule(12, 1, 4) }
        assertFailsWith<IllegalArgumentException> { validRefreshSchedule(12, 12, 24) }
    }

    private class Fixture(val persistence: ServerTestPersistence) {
        val backoff = RefreshBackoff()
        val schedules = InMemoryPlaylistScheduleStore()
        val executed = java.util.concurrent.CopyOnWriteArrayList<RefreshRequest>()
        @Volatile var now = System.currentTimeMillis()
        @Volatile var busy = false
        @Volatile var failing = false
        var beforeRefresh: suspend () -> Unit = {}
        lateinit var scheduler: PlaylistRefreshScheduler

        suspend fun insert(playlist: Playlist) = persistence.storage.playlists.insert(playlist)
    }

    private fun withScheduler(
        tickMs: Long = PlaylistRefreshScheduler.DEFAULT_TICK_MS,
        maxDeferMs: Long = PlaylistRefreshScheduler.DEFAULT_MAX_DEFER_MS,
        block: suspend (Fixture) -> Unit,
    ) = runBlocking {
        val persistence = ServerTestPersistence("refresh-scheduler")
        try {
            val fixture = Fixture(persistence)
            val clock = ServerClock { fixture.now }
            val refreshes = PlaylistRefreshCoordinator(fixture.backoff, clock) {
                fixture.executed += it
                fixture.beforeRefresh()
                if (fixture.failing) throw IOException("provider down")
                ok
            }
            fixture.scheduler = PlaylistRefreshScheduler(
                persistence.storage,
                fixture.schedules,
                refreshes,
                fixture.backoff,
                { fixture.busy },
                clock,
                tickMs,
                maxDeferMs,
            )
            persistence.closeBeforeDatabase {
                fixture.scheduler.close()
                refreshes.close()
            }
            withContext(Dispatchers.IO) { block(fixture) }
        } finally {
            persistence.close()
        }
    }
}
