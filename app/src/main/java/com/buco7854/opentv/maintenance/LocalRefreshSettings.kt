package com.buco7854.opentv.maintenance

import android.content.SharedPreferences
import androidx.core.content.edit
import com.buco7854.opentv.core.repo.RefreshSchedule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Device-only maintenance choices for one local playlist. Hub playlists are server-owned. */
data class LocalRefreshSettings(
    val schedule: RefreshSchedule = RefreshSchedule(),
    /** Scheduled work for this playlist waits for an unmetered network. Manual refresh ignores it. */
    val wifiOnly: Boolean = false,
)

/** Kept outside Room on purpose: schedules are preferences, not catalog state. */
interface LocalRefreshSettingsStore {
    /** Bumps on every write so observers can re-read and reschedule. */
    val revision: StateFlow<Long>
    fun get(playlistId: Long): LocalRefreshSettings
    fun set(playlistId: Long, settings: LocalRefreshSettings)
    fun pruneMissing(existingIds: Set<Long>)
}

class SharedPrefsLocalRefreshSettings(
    private val prefs: SharedPreferences,
) : LocalRefreshSettingsStore {
    private val mutableRevision = MutableStateFlow(0L)
    override val revision: StateFlow<Long> = mutableRevision

    override fun get(playlistId: Long): LocalRefreshSettings {
        val defaults = RefreshSchedule()
        return LocalRefreshSettings(
            schedule = sanitizedSchedule(
                intervalHours = prefs.getInt(key(playlistId, INTERVAL), defaults.intervalHours),
                guideIntervalHours = prefs.getInt(key(playlistId, GUIDE_INTERVAL), defaults.guideIntervalHours),
                preferredHour = prefs.getInt(key(playlistId, HOUR), defaults.preferredHour),
            ),
            wifiOnly = prefs.getBoolean(key(playlistId, WIFI_ONLY), false),
        )
    }

    override fun set(playlistId: Long, settings: LocalRefreshSettings) {
        val schedule = settings.schedule
        prefs.edit {
            putInt(key(playlistId, INTERVAL), schedule.intervalHours)
            putInt(key(playlistId, GUIDE_INTERVAL), schedule.guideIntervalHours)
            putInt(key(playlistId, HOUR), schedule.preferredHour)
            putBoolean(key(playlistId, WIFI_ONLY), settings.wifiOnly)
        }
        mutableRevision.update { it + 1 }
    }

    override fun pruneMissing(existingIds: Set<Long>) {
        val stale = prefs.all.keys.filter { stored ->
            stored.substringBefore('.').toLongOrNull()?.let { it !in existingIds } == true
        }
        if (stale.isEmpty()) return
        prefs.edit { stale.forEach(::remove) }
        mutableRevision.update { it + 1 }
    }

    private fun key(playlistId: Long, field: String) = "$playlistId.$field"

    companion object {
        const val PREFS_NAME = "local_refresh_schedules"
        private const val INTERVAL = "interval"
        private const val GUIDE_INTERVAL = "guideInterval"
        private const val HOUR = "hour"
        private const val WIFI_ONLY = "wifiOnly"
    }
}

/** The intervals the shared schedule policy accepts; 0 disables that part. */
val REFRESH_INTERVAL_CHOICES: List<Int> get() = RefreshSchedule.intervals

/** A tampered or obsolete stored value falls back to the default instead of breaking scheduling. */
internal fun sanitizedSchedule(intervalHours: Int, guideIntervalHours: Int, preferredHour: Int): RefreshSchedule {
    val defaults = RefreshSchedule()
    return RefreshSchedule(
        intervalHours = intervalHours.takeIf { it in RefreshSchedule.intervals } ?: defaults.intervalHours,
        guideIntervalHours = guideIntervalHours.takeIf { it in RefreshSchedule.intervals }
            ?: defaults.guideIntervalHours,
        preferredHour = preferredHour.takeIf { it in 0..23 } ?: defaults.preferredHour,
    )
}
