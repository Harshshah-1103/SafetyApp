package com.safepath.app.domain.model

sealed interface TrackingState {
    data object Idle : TrackingState
    data object GpsActive : TrackingState
    data class EnforcedNetworkMode(val reason: String) : TrackingState
    data class NetworkFallback(val reason: String) : TrackingState
    data class OfflineQueued(val pendingCount: Int) : TrackingState
}
