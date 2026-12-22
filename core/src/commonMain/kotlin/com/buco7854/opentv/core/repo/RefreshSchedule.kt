package com.buco7854.opentv.core.repo

import com.buco7854.opentv.core.model.Playlist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Wall-clock slots keep a late wake-up from shifting every subsequent update. */
data class RefreshSchedule(
    val intervalHours: Int = 12,
    val guideIntervalHours: Int = 12,
    val preferredHour: Int = 4,
) {
    companion object {
        val intervals = listOf(0, 6, 12, 24, 48)
    }

    init {
        require(intervalHours in intervals && guideIntervalHours in intervals)
        require(preferredHour in 0..23)
    }

    fun nextCatalogMs(lastSuccessMs: Long): Long? = nextSlot(lastSuccessMs, intervalHours)
    fun nextGuideMs(lastSuccessMs: Long): Long? = nextSlot(lastSuccessMs, guideIntervalHours)

    internal fun nextSlot(
        lastSuccessMs: Long,
        hours: Int,
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): Long? {
        if (hours == 0) return null
        if (lastSuccessMs <= 0) return 0
        val lastDate = Instant.fromEpochMilliseconds(lastSuccessMs).toLocalDateTime(zone).date
        fun slot(days: Int, hour: Int): Long {
            val date = lastDate.plus(days, DateTimeUnit.DAY)
            return LocalDateTime(date.year, date.month, date.day, hour, 0)
                .toInstant(zone).toEpochMilliseconds()
        }
        if (hours > 24) return slot(hours / 24, preferredHour)
        val firstHour = preferredHour % hours
        for (hour in firstHour until 24 step hours) {
            val time = slot(0, hour)
            if (time > lastSuccessMs) return time
        }
        return slot(1, firstHour)
    }
}

/** A playlist whose catalog can be fetched again; file imports only have a guide to refresh. */
val Playlist.hasRemoteCatalog: Boolean get() = url != null || xtreamBase != null

/** When each part is next due, or null when it is disabled or has no source. */
data class RefreshDue(val catalogMs: Long?, val guideMs: Long?)

fun RefreshSchedule.dueFor(playlist: Playlist, eligibleAtMs: Long = 0): RefreshDue = RefreshDue(
    catalogMs = nextCatalogMs(playlist.lastRefreshedMs)
        ?.takeIf { playlist.hasRemoteCatalog }
        ?.coerceAtLeast(eligibleAtMs),
    guideMs = nextGuideMs(playlist.epgLastRefreshedMs)
        ?.takeIf { playlist.epgUrl != null }
        ?.coerceAtLeast(eligibleAtMs),
)

/** Per-source retry state owned by the refresh coordinator. Never delays an explicit refresh. */
class RefreshBackoff {
    private data class Retry(val delayMinutes: Int, val nextMs: Long)
    private val retries = MutableStateFlow<Map<Long, Retry>>(emptyMap())

    fun eligibleAt(playlistId: Long): Long = retries.value[playlistId]?.nextMs ?: 0L

    fun failed(playlistId: Long, nowMs: Long) {
        retries.update { current ->
            val minutes = current[playlistId]?.let { minOf(it.delayMinutes * 2, 360) } ?: 5
            current + (playlistId to Retry(minutes, nowMs + minutes * 60_000L))
        }
    }

    fun succeeded(playlistId: Long) {
        retries.update { it - playlistId }
    }
}
