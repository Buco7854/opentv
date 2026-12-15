package com.buco7854.opentv.data.prefs

import org.json.JSONObject

/** Device-local choices scoped to one playback target. */
internal data class PlaybackChoices(
    val audio: SavedTrack? = null,
    val subtitle: SavedTrack? = null,
    val remuxAudio: SavedTrack? = null,
    val speed: Float? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("audio", audio?.toJson())
        .put("subtitle", subtitle?.toJson())
        .put("remuxAudio", remuxAudio?.toJson())
        .put("speed", speed?.toDouble())

    fun withDefaults(defaults: PlaybackChoices) = PlaybackChoices(
        audio = audio ?: defaults.audio,
        subtitle = subtitle ?: defaults.subtitle,
        remuxAudio = remuxAudio ?: defaults.remuxAudio,
        speed = speed ?: defaults.speed,
    )

    companion object {
        fun fromJson(value: JSONObject?): PlaybackChoices = PlaybackChoices(
            audio = value?.optJSONObject("audio")?.let(SavedTrack::fromJson),
            subtitle = value?.optJSONObject("subtitle")?.let(SavedTrack::fromJson),
            remuxAudio = value?.optJSONObject("remuxAudio")?.let(SavedTrack::fromJson)
                ?: value?.optInt("remuxAudio", -1)?.takeIf { it >= 0 }?.let { SavedTrack(it, "") },
            speed = value?.optDouble("speed")?.toFloat()?.takeIf { it in 0.5f..2f },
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
