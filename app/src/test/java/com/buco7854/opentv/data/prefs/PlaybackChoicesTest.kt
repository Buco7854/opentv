package com.buco7854.opentv.data.prefs

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackChoicesTest {
    @Test
    fun choicesAreRestoredByTitleAfterReopeningPreferences() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val choices = PlaybackChoices(
            audio = SavedTrack(1, "fr|French|0"),
            subtitle = SavedTrack.Off,
            remuxAudio = SavedTrack(2, "French"),
            speed = 1.5f,
        )

        PlayerPrefs(context).savePlaybackChoices("hub:1:episode-7", null) { choices }

        val reopened = PlayerPrefs(context)
        assertEquals(choices, reopened.playbackChoices("hub:1:episode-7"))
        assertEquals(PlaybackChoices(), reopened.playbackChoices("hub:1:episode-8"))

        assertEquals(choices, reopened.playbackChoices("hub:1:episode-7", "legacy-series"))
        assertEquals(choices, reopened.playbackChoices("hub:1:episode-8", "legacy-series"))
    }

    @Test
    fun episodesInheritSeriesChoicesAndKeepTheirOwnOverrides() = runBlocking {
        val prefs = PlayerPrefs(RuntimeEnvironment.getApplication())
        val series = "hub:1:playlist:2:series:example"
        val french = SavedTrack(2, "French")
        prefs.savePlaybackChoices("series-fixture:episode-7", series) {
            copy(remuxAudio = french, subtitle = SavedTrack.Off, speed = 1.5f)
        }

        assertEquals(
            PlaybackChoices(subtitle = SavedTrack.Off, remuxAudio = french, speed = 1.5f),
            prefs.playbackChoices("series-fixture:episode-8", series),
        )
        prefs.savePlaybackChoices("series-fixture:episode-8", series) { copy(speed = 1f) }

        assertEquals(1.5f, prefs.playbackChoices("series-fixture:episode-7", series).speed)
        assertEquals(1f, prefs.playbackChoices("series-fixture:episode-9", series).speed)
        assertEquals(PlaybackChoices(), prefs.playbackChoices("series-fixture:episode-10", "another-series"))
    }

}
