package com.buco7854.opentv.data.prefs

import org.json.JSONObject

/** Device-local choices scoped to one playback target. */
internal data class PlaybackChoices(
    val audio: SavedTrack? = null,
    val subtitle: SavedTrack? = null,
    val remuxAudio: Int? = null,
    val speed: Float = 1f,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("audio", audio?.toJson())
        .put("subtitle", subtitle?.toJson())
        .put("remuxAudio", remuxAudio)
        .put("speed", speed.toDouble())

    companion object {
        fun fromJson(value: JSONObject?): PlaybackChoices = PlaybackChoices(
            audio = value?.optJSONObject("audio")?.let(SavedTrack::fromJson),
            subtitle = value?.optJSONObject("subtitle")?.let(SavedTrack::fromJson),
            remuxAudio = value?.optInt("remuxAudio", -1)?.takeIf { it >= 0 },
            speed = value?.optDouble("speed", 1.0)?.toFloat()?.takeIf { it in 0.5f..2f } ?: 1f,
        )
    }
}

internal data class SavedTrack(val index: Int, val signature: String) {
    fun toJson(): JSONObject = JSONObject().put("index", index).put("signature", signature)

    companion object {
        val Off = SavedTrack(-1, "")

        fun fromJson(value: JSONObject): SavedTrack? {
            val index = value.optInt("index", -2)
            return if (index >= -1) SavedTrack(index, value.optString("signature")) else null
        }
    }
}
