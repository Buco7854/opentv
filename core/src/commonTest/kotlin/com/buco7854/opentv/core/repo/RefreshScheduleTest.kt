package com.buco7854.opentv.core.repo

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Instant

class RefreshScheduleTest {
    private fun ms(value: String) = Instant.parse(value).toEpochMilliseconds()

    @Test
    fun slotsAreLocalAndIndependent() {
        val schedule = RefreshSchedule(12, 0, 16)
        assertNull(schedule.nextGuideMs(0))
        assertEquals(0L, schedule.nextCatalogMs(0))
        val utc = TimeZone.UTC
        val morning = ms("2026-02-01T04:00:00Z")
        val afternoon = ms("2026-02-01T16:00:00Z")
        assertEquals(morning, schedule.nextSlot(morning - 1, 12, utc))
        assertEquals(afternoon, schedule.nextSlot(morning, 12, utc))
        assertEquals(ms("2026-02-02T04:00:00Z"), schedule.nextSlot(afternoon + 175_000, 12, utc))
        assertEquals(ms("2026-02-03T16:00:00Z"), schedule.nextSlot(afternoon, 48, utc))
        assertFailsWith<IllegalArgumentException> { RefreshSchedule(1) }
        assertFailsWith<IllegalArgumentException> { RefreshSchedule(preferredHour = 24) }
    }

    @Test
    fun localHourSurvivesDaylightSaving() {
        val paris = TimeZone.of("Europe/Paris")
        val schedule = RefreshSchedule()
        assertEquals(ms("2026-03-29T02:00:00Z"), schedule.nextSlot(ms("2026-03-28T15:00:00Z"), 12, paris))
    }

    @Test
    fun retriesAreBoundedPerPlaylistAndClearOnSuccess() {
        val retry = RefreshBackoff()
        retry.failed(1, 0)
        assertEquals(300_000L, retry.eligibleAt(1))
        assertEquals(0L, retry.eligibleAt(2))
        repeat(30) { retry.failed(1, 100) }
        assertEquals(21_600_100L, retry.eligibleAt(1))
        retry.succeeded(1)
        assertEquals(0L, retry.eligibleAt(1))
    }
}
