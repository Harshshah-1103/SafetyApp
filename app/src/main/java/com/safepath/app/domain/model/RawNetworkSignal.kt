package com.safepath.app.domain.model

/**
 * Raw Wi-Fi BSSID or Cell ID telemetry attached to fixes so the backend can
 * triangulate position when satellite GPS is blocked.
 */
data class RawNetworkSignal(
    val type: SignalType,
    val identifier: String,
    val signalStrengthDbm: Int,
    val metadata: String = ""
) {
    enum class SignalType { WIFI_BSSID, CELL_ID }
}
