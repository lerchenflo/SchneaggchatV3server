package com.lerchenflo.schneaggchatv3server.chat.extensions.model

enum class RoutePointKind {
    STOP,
    WAYPOINT,
    ACCOMMODATION,
    POI,
    TRANSFER, // switching vehicle ("Umstieg"); name required, may carry continueTransportMode
}
