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
            remuxAudio = 2,
            speed = 1.5f,
        )

        PlayerPrefs(context).savePlaybackChoices("hub:1:episode-7", choices)

        val reopened = PlayerPrefs(context)
        assertEquals(choices, reopened.playbackChoices("hub:1:episode-7"))
        assertEquals(PlaybackChoices(), reopened.playbackChoices("hub:1:episode-8"))
    }
}
