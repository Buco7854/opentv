package com.buco7854.opentv.maintenance

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.buco7854.opentv.core.repo.RefreshSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalRefreshSettingsTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("refresh-settings-test", Context.MODE_PRIVATE)
        .also { it.edit().clear().commit() }
    private val store = SharedPrefsLocalRefreshSettings(prefs)

    @Test
    fun `unknown playlists use the shared defaults`() {
        assertEquals(LocalRefreshSettings(), store.get(7))
    }

    @Test
    fun `choices round trip and bump the revision`() {
        val before = store.revision.value
        val chosen = LocalRefreshSettings(RefreshSchedule(6, 48, 22), wifiOnly = true)

        store.set(7, chosen)

        assertEquals(chosen, store.get(7))
        assertTrue(store.revision.value > before)
    }

    @Test
    fun `invalid stored values fall back instead of crashing the scheduler`() {
        prefs.edit().putInt("7.interval", 5).putInt("7.hour", 99).commit()

        val schedule = store.get(7).schedule

        assertEquals(RefreshSchedule().intervalHours, schedule.intervalHours)
        assertEquals(RefreshSchedule().preferredHour, schedule.preferredHour)
    }

    @Test
    fun `deleted playlists lose their choices`() {
        store.set(7, LocalRefreshSettings(wifiOnly = true))
        store.set(8, LocalRefreshSettings(wifiOnly = true))

        store.pruneMissing(setOf(8))

        assertEquals(LocalRefreshSettings(), store.get(7))
        assertTrue(store.get(8).wifiOnly)
    }
}
