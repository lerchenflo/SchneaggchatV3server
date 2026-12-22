package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse

enum class SettingKind { CHOICE, BOOL }

/**
 * One setting of a game, sent to the app, which builds its settings screen from it. The values are
 * strings for CHOICE and booleans for BOOL. [resetsReady]: a change makes everybody confirm again.
 */
data class SettingSpec(
    val key: String,
    val kind: SettingKind,
    val options: List<String>?,
    val default: Any,
    val resetsReady: Boolean,
) {
    fun accepts(value: Any): Boolean = when (kind) {
        SettingKind.CHOICE -> value is String && value in options.orEmpty()
        SettingKind.BOOL -> value is Boolean
    }

    companion object {
        fun choice(key: String, options: List<String>, default: String, resetsReady: Boolean) =
            SettingSpec(key, SettingKind.CHOICE, options, default, resetsReady)

        fun bool(key: String, default: Boolean, resetsReady: Boolean) =
            SettingSpec(key, SettingKind.BOOL, options = null, default = default, resetsReady = resetsReady)
    }
}

/** [current] with the values of [patch]; an unknown key or value refuses the whole patch. */
fun List<SettingSpec>.applyPatch(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> {
    patch.forEach { (key, value) ->
        val spec = find { it.key == key } ?: refuse(ErrorCode.BAD_SETTINGS, "Unknown setting ${key.take(30)}")
        if (!spec.accepts(value)) refuse(ErrorCode.BAD_SETTINGS, "Value not allowed for $key")
    }
    return current + patch
}
