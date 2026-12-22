package com.buco7854.opentv.maintenance

import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.repo.RefreshBackoff
import com.buco7854.opentv.core.repo.RefreshSchedule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CatalogMaintenanceTest {
    private val now = 1_800_000_000_000L
    private val store = LinkedHashMap<Long, Playlist>()
    private val choices = FakeSettings()
    private val calls = mutableListOf<String>()
    private var playing = false
    private var metered = false
    private var catalogFailure: Exception? = null
    private var catalogGate: CompletableDeferred<Unit>? = null
    private var silentCatalog = false
    private val backoff = RefreshBackoff()

    private val refresher = object : MaintenanceRefresher {
        override suspend fun catalog(playlistId: Long, manual: Boolean) {
            calls += "catalog:$playlistId:${if (manual) "manual" else "scheduled"}"
            catalogGate?.await()
            catalogFailure?.let { throw it }
            if (silentCatalog) return
            store[playlistId] = store.getValue(playlistId).copy(lastRefreshedMs = now)
        }

        override suspend fun guide(playlistId: Long, manual: Boolean) {
            calls += "guide:$playlistId:${if (manual) "manual" else "scheduled"}"
            store[playlistId] = store.getValue(playlistId).copy(epgLastRefreshedMs = now)
        }
    }

    private val maintenance = CatalogMaintenance(
        playlists = { store.values.toList() },
        playlist = { store[it] },
        refresher = refresher,
        settings = choices,
        backoff = backoff,
        playbackActive = { playing },
        networkMetered = { metered },
        nowMs = { now },
    )

    private fun add(id: Long, lastCatalog: Long = 0, lastGuide: Long = 0, epg: String? = "http://guide") {
        store[id] = Playlist(
            id = id, name = "P$id", url = "http://list/$id", epgUrl = epg,
            lastRefreshedMs = lastCatalog, epgLastRefreshedMs = lastGuide,
        )
    }

    @Test
    fun `scheduled run refreshes only the due parts`() = runTest {
        add(1, lastCatalog = 0, lastGuide = now)

        assertEquals(ScheduledRunOutcome.COMPLETED, maintenance.runDue())

        assertEquals(listOf("catalog:1:scheduled"), calls)
    }

    @Test
    fun `a freshly refreshed playlist is not touched`() = runTest {
        add(1, lastCatalog = now, lastGuide = now)

        maintenance.runDue()

        assertTrue(calls.isEmpty())
        assertTrue(maintenance.plan().anyNetworkAtMs!! > now)
    }

    @Test
    fun `active playback defers due work without starting it`() = runTest {
        add(1)
        playing = true

        assertEquals(ScheduledRunOutcome.DEFERRED_FOR_PLAYBACK, maintenance.runDue())

        assertTrue(calls.isEmpty())
    }

    @Test
    fun `playback does not defer a run with nothing due`() = runTest {
        add(1, lastCatalog = now, lastGuide = now)
        playing = true

        assertEquals(ScheduledRunOutcome.COMPLETED, maintenance.runDue())
    }

    @Test
    fun `wifi only playlists wait for an unmetered network on their own wake`() = runTest {
        add(1)
        add(2)
        choices.set(1, LocalRefreshSettings(wifiOnly = true))
        metered = true

        maintenance.runDue()

        assertEquals(listOf("catalog:2:scheduled", "guide:2:scheduled"), calls)
        val plan = maintenance.plan()
        assertEquals(0L, plan.unmeteredAtMs)
        assertTrue(plan.anyNetworkAtMs!! > now)
    }

    @Test
    fun `disabled parts are never scheduled`() = runTest {
        add(1)
        choices.set(1, LocalRefreshSettings(RefreshSchedule(intervalHours = 0, guideIntervalHours = 0)))

        maintenance.runDue()

        assertTrue(calls.isEmpty())
        assertNull(maintenance.plan().anyNetworkAtMs)
        assertNull(maintenance.plan().unmeteredAtMs)
    }

    @Test
    fun `a failure is reported and backs off the next attempt`() = runTest {
        add(1, lastGuide = now)
        catalogFailure = IOException("offline")

        maintenance.runDue()

        assertTrue(1L in maintenance.state.value.failedPlaylistIds)
        assertTrue(maintenance.plan().anyNetworkAtMs!! > now)
        calls.clear()
        maintenance.runDue()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `a silent no-op backs off quietly instead of spinning`() = runTest {
        add(1, lastGuide = now)
        silentCatalog = true

        maintenance.runDue()

        assertFalse(1L in maintenance.state.value.failedPlaylistIds)
        assertTrue(backoff.eligibleAt(1) > now)
    }

    @Test
    fun `manual refresh is forced and ignores network and playback preferences`() = runTest {
        add(1, lastCatalog = now, lastGuide = now)
        choices.set(1, LocalRefreshSettings(wifiOnly = true))
        metered = true
        playing = true

        assertEquals(ManualRefreshResult.Refreshed, maintenance.refreshNow(1))

        assertEquals(listOf("catalog:1:manual", "guide:1:manual"), calls)
    }

    @Test
    fun `manual refresh reports a playlist without a guide`() = runTest {
        add(1, epg = null)

        assertEquals(ManualRefreshResult.RefreshedWithoutGuide, maintenance.refreshNow(1))
    }

    @Test
    fun `manual success clears a scheduled failure`() = runTest {
        add(1, lastGuide = now)
        catalogFailure = IOException("offline")
        maintenance.runDue()
        catalogFailure = null

        maintenance.refreshNow(1)

        assertFalse(1L in maintenance.state.value.failedPlaylistIds)
        assertEquals(0L, backoff.eligibleAt(1))
    }

    @Test
    fun `manual and scheduled refresh never overlap`() = runTest {
        add(1, lastGuide = now)
        val gate = CompletableDeferred<Unit>()
        catalogGate = gate
        val scheduled = async { maintenance.runDue() }
        runCurrent()
        assertTrue(maintenance.busy)
        assertEquals(1L, maintenance.state.value.runningPlaylistId)

        val manual = async { maintenance.refreshNow(1) }
        runCurrent()
        assertEquals(listOf("catalog:1:scheduled"), calls)

        gate.complete(Unit)
        scheduled.await()
        manual.await()
        assertEquals(listOf("catalog:1:scheduled", "catalog:1:manual", "guide:1:manual"), calls)
        assertNull(maintenance.state.value.runningPlaylistId)
        assertFalse(maintenance.busy)
    }

    @Test
    fun `file imports without a guide have nothing to maintain`() = runTest {
        store[1] = Playlist(id = 1, name = "File", url = null)

        maintenance.runDue()

        assertTrue(calls.isEmpty())
        assertNull(maintenance.plan().anyNetworkAtMs)
    }

    private class FakeSettings : LocalRefreshSettingsStore {
        private val values = HashMap<Long, LocalRefreshSettings>()
        private val mutableRevision = MutableStateFlow(0L)
        override val revision: StateFlow<Long> = mutableRevision
        override fun get(playlistId: Long) = values[playlistId] ?: LocalRefreshSettings()
        override fun set(playlistId: Long, settings: LocalRefreshSettings) {
            values[playlistId] = settings
            mutableRevision.value++
        }
        override fun pruneMissing(existingIds: Set<Long>) {
            values.keys.retainAll(existingIds)
        }
    }
}
