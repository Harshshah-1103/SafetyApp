package com.safepath.app.domain.model

enum class LocationSource {
    GPS,
    FUSED,
    WIFI,
    CELL,
    ENFORCED_WIFI,
    ENFORCED_CELL,
    CACHED,
    IP,
    MANUAL
}
