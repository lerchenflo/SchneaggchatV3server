package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

// The enum names are the setting values on the wire.
enum class IoMode { TEAMS, SOLO }

enum class ZoneMode { SHRINK_AND_STOP, CLOSE_COMPLETELY, OFF }

enum class RespawnMode { OFF, FREE }

enum class MapSize(val sizeModifier: Double) { AUTO(1.0), SMALL(0.8), LARGE(1.25) }

data class IoSettings(
    val mode: IoMode = IoMode.TEAMS,
    /** Only used in [IoMode.TEAMS]. */
    val teamCount: Int = 2,
    val zone: ZoneMode = ZoneMode.SHRINK_AND_STOP,
    val roundSeconds: Int = 180,
    val respawn: RespawnMode = RespawnMode.OFF,
    val mapSize: MapSize = MapSize.AUTO,
    val fillWithBots: Boolean = true,
)
