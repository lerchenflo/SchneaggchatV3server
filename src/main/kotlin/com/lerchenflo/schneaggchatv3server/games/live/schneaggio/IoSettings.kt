package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

// The enum names are the setting values on the wire.
enum class IoMode { TEAMS, SOLO }

enum class ZoneMode { SHRINK_AND_STOP, CLOSE_COMPLETELY, OFF }

/** [BOT]: a player who dies goes on as a living bot of the own team. */
enum class RespawnMode { OFF, FREE, BOT }

enum class MapSize(val sizeModifier: Double) { AUTO(1.0), SMALL(0.8), LARGE(1.25) }

/** [MEDIUM]: bots of all skills, mixed. */
enum class IoBotLevel { EASY, MEDIUM, HARD }

data class IoSettings(
    val mode: IoMode = IoMode.TEAMS,
    /** Only used in [IoMode.TEAMS]. */
    val teamCount: Int = 2,
    val zone: ZoneMode = ZoneMode.SHRINK_AND_STOP,
    val roundSeconds: Int = 180,
    /** 1, or 3 for best of three. */
    val bestOf: Int = 1,
    val respawn: RespawnMode = RespawnMode.OFF,
    val extras: Boolean = true,
    val mapSize: MapSize = MapSize.AUTO,
    /** Wanted by the host; with teams the real number is the one that keeps them even. */
    val bots: Int = 3,
    val botLevel: IoBotLevel = IoBotLevel.MEDIUM,
)
