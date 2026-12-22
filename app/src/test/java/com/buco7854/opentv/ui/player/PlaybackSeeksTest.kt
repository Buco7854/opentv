package com.buco7854.opentv.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSeeksTest {
    @Test
    fun repeatedSeeksAcrossTheTimelineOnlyLoadFirstAndLastPositions() = runTest {
        val jumps = mutableListOf<Long>()
        val seeks = PlaybackSeeks(this, 0, jumps::add)
        seeks.request(60_000, 900_000)
        repeat(100) {
            advanceTimeBy(25)
            seeks.request(if (it % 2 == 0) 850_000 else 5_000, 900_000)
        }
        assertEquals(listOf(60_000L), jumps)
        assertEquals(5_000L, seeks.pendingMs)
        advanceUntilIdle()
        assertEquals(listOf(60_000L, 5_000L), jumps)
        assertNull(seeks.pendingMs)
        seeks.request(12_000, 900_000)
        assertEquals(12_000L, jumps.last())
    }

    @Test
    fun repeatedRelativeJumpsAccumulateAndClampAtBothEnds() = runTest {
        var current = 5_000L
        val seeks = PlaybackSeeks(this, 0) { current = it }
        fun step(amount: Long) = seeks.request((seeks.pendingMs ?: current) + amount, 60_000)
        step(-10_000)
        assertEquals(0L, current)
        repeat(7) { step(10_000) }
        assertEquals(60_000L, seeks.pendingMs)
        repeat(3) { step(-10_000) }
        advanceUntilIdle()
        assertEquals(30_000L, current)
    }

    @Test
    fun jumpingToTheEndThenRewindingDoesNotFinishPlayback() = runTest {
        val jumps = mutableListOf<Long>()
        val seeks = PlaybackSeeks(this, 0, jumps::add)
        seeks.request(125_000, 120_000)
        assertEquals(120_000L, seeks.pendingMs)
        advanceTimeBy(80)
        seeks.request(requireNotNull(seeks.pendingMs) - 30_000, 120_000)
        advanceUntilIdle()
        assertEquals(listOf(90_000L), jumps)
    }

    @Test
    fun transientCreditsSeekNeverReachesThePositionSavedByPeriodicProgress() = runTest {
        val jumps = mutableListOf<Long>()
        val seeks = PlaybackSeeks(this, 0, jumps::add)
        seeks.request(580_000, 600_000)
        advanceTimeBy(80)
        seeks.request(90_000, 600_000)
        advanceUntilIdle()
        assertEquals(listOf(90_000L), jumps)
    }

    @Test
    fun intentionalSeekToEndStillCompletesOnce() = runTest {
        val jumps = mutableListOf<Long>()
        val seeks = PlaybackSeeks(this, 0, jumps::add)
        repeat(12) {
            seeks.request(120_000, 120_000)
            advanceTimeBy(40)
        }
        assertTrue(jumps.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(120_000L), jumps)
        assertNull(seeks.pendingMs)
    }

    @Test
    fun explicitJumpAndThenRoomOrMediaReplacementSupersedeOldWork() = runTest {
        val jumps = mutableListOf<Long>()
        val seeks = PlaybackSeeks(this, 73_000, jumps::add)
        seeks.request(3_000, 120_000)
        seeks.request(29_000, 120_000)
        seeks.resumeIfPossible(120_000, seekable = true, live = false)
        assertEquals(29_000L, seeks.pendingMs)
        seeks.reset()
        assertNull(seeks.pendingMs)
        seeks.request(10_000, 120_000)
        advanceUntilIdle()
        assertEquals(listOf(3_000L, 10_000L), jumps)
    }

    @Test
    fun resumeUsesFirstSeekableVodTimelineExactlyOnce() = runTest {
        val jumps = mutableListOf<Long>()
        val seeks = PlaybackSeeks(this, 65_000, jumps::add)
        seeks.resumeIfPossible(-1, seekable = true, live = false)
        seeks.resumeIfPossible(120_000, seekable = false, live = false)
        seeks.resumeIfPossible(120_000, seekable = true, live = true)
        assertTrue(jumps.isEmpty())
        repeat(3) { seeks.resumeIfPossible(120_000, seekable = true, live = false) }
        assertEquals(listOf(65_000L), jumps)
    }
}
