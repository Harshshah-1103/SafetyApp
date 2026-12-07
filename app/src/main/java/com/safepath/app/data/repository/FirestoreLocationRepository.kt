package com.safepath.app.data.repository

import android.content.Context
import android.location.LocationManager
import android.util.Log
import androidx.core.location.LocationManagerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.data.local.entity.toDomain
import com.safepath.app.data.local.entity.toEntity
import com.safepath.app.data.location.BatteryStatusProvider
import com.safepath.app.domain.model.DeviceHealth
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal
import com.safepath.app.domain.model.TrackingState
import com.safepath.app.domain.repository.LocationRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-first repository combining Room DB write-ahead caching with real-time
 * Cloud Firestore synchronization across Child and Parent devices.
 */
@Singleton
class FirestoreLocationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationDao: LocationDao,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val firestore: FirebaseFirestore,
    private val auth: FirebaseAuth
) : LocationRepository {

    private val _cloudSyncErrorFlow = MutableStateFlow<String?>(null)
    override val cloudSyncErrorFlow: Flow<String?> = _cloudSyncErrorFlow.asStateFlow()

    private suspend fun ensureSignedInUid(): String? {
        auth.currentUser?.uid?.let { return it }
        return try {
            val uid = auth.signInAnonymously().await().user?.uid
            _cloudSyncErrorFlow.value = null
            uid
        } catch (e: Exception) {
            Log.e(TAG, "Firebase auth failed: ${e.message}")
            _cloudSyncErrorFlow.value =
                "Enable Anonymous Sign-In in Firebase Console to sync across phones (${e.localizedMessage ?: "Auth unavailable"})."
            null
        }
    }

    override suspend fun recordLocation(payload: LocationPayload): Long {
        if (payload.source == LocationSource.CACHED) {
            val latest = locationDao.getLatestValid()
            if (latest != null &&
                latest.latitude == payload.latitude &&
                latest.longitude == payload.longitude &&
                latest.timestamp == payload.timestamp
            ) {
                return latest.id
            }
        }
        val rowId = locationDao.insert(payload.toEntity())
        locationDao.trimToLast100()
        return rowId
    }

    override suspend fun syncLocationToBackend(payload: LocationPayload): Boolean {
        if (payload.latitude == 0.0 && payload.longitude == 0.0) {
            if (payload.id > 0L) {
                locationDao.markSynced(listOf(payload.id))
            }
            return true
        }
        val uid = ensureSignedInUid() ?: return false
        if (!DEVICE_ID_REGEX.matches(payload.deviceId)) return false

        return try {
            val deviceRef = firestore.collection(COLLECTION_DEVICES).document(payload.deviceId)
            val existing = deviceRef.get().await()

            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val gpsEnabled = lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
            val osLocationEnabled = lm != null &&
                runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)

            if (!existing.exists()) {
                val createMap = hashMapOf<String, Any>(
                    "deviceId" to payload.deviceId,
                    "ownerUid" to uid,
                    "latitude" to payload.latitude,
                    "longitude" to payload.longitude,
                    "accuracy" to payload.accuracy.toDouble(),
                    "source" to payload.source.name,
                    "batteryLevel" to payload.batteryLevel,
                    "isGpsEnabled" to gpsEnabled,
                    "isOsLocationEnabled" to osLocationEnabled,
                    "isEnforced" to payload.isEnforced,
                    "enforcementReason" to (payload.enforcementReason ?: ""),
                    "isTrackingActive" to true,
                    "signalCount" to payload.rawNetworkData.size.coerceAtMost(50),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                deviceRef.set(createMap).await()
            } else if (existing.getString("ownerUid") == uid) {
                val prevAccuracy = existing.getDouble("accuracy") ?: Double.MAX_VALUE
                val prevLat = existing.getDouble("latitude") ?: 0.0
                val prevLng = existing.getDouble("longitude") ?: 0.0
                val prevSource = existing.getString("source") ?: payload.source.name
                val hasAccurateExisting = prevAccuracy <= 250.0 && (prevLat != 0.0 || prevLng != 0.0)
                val incomingIsCoarseIp = payload.source == LocationSource.IP || payload.accuracy >= 5000f

                val updateMap = hashMapOf<String, Any>(
                    "latitude" to if (hasAccurateExisting && incomingIsCoarseIp) prevLat else payload.latitude,
                    "longitude" to if (hasAccurateExisting && incomingIsCoarseIp) prevLng else payload.longitude,
                    "accuracy" to if (hasAccurateExisting && incomingIsCoarseIp) prevAccuracy else payload.accuracy.toDouble(),
                    "source" to if (hasAccurateExisting && incomingIsCoarseIp) prevSource else payload.source.name,
                    "batteryLevel" to payload.batteryLevel,
                    "isGpsEnabled" to gpsEnabled,
                    "isOsLocationEnabled" to osLocationEnabled,
                    "isEnforced" to payload.isEnforced,
                    "enforcementReason" to (payload.enforcementReason ?: ""),
                    "isTrackingActive" to true,
                    "signalCount" to payload.rawNetworkData.size.coerceAtMost(50),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                deviceRef.update(updateMap).await()
            }

            val hasAccuratePin = existing.exists() &&
                (existing.getDouble("accuracy") ?: Double.MAX_VALUE) <= 250.0 &&
                ((existing.getDouble("latitude") ?: 0.0) != 0.0 || (existing.getDouble("longitude") ?: 0.0) != 0.0)
            val isCoarseIp = payload.source == LocationSource.IP || payload.accuracy >= 5000f

            if (!(hasAccuratePin && isCoarseIp) && payload.source != LocationSource.CACHED) {
                val locDocId = "fix_${payload.timestamp}_${payload.id.coerceAtLeast(0L)}"
                val signals = payload.rawNetworkData.take(20).map { sig ->
                    hashMapOf(
                        "type" to sig.type.name,
                        "identifier" to sig.identifier,
                        "signalStrengthDbm" to sig.signalStrengthDbm,
                        "metadata" to sig.metadata
                    )
                }
                val locMap = hashMapOf<String, Any>(
                    "deviceId" to payload.deviceId,
                    "ownerUid" to uid,
                    "latitude" to payload.latitude,
                    "longitude" to payload.longitude,
                    "accuracy" to payload.accuracy.toDouble(),
                    "timestamp" to payload.timestamp,
                    "source" to payload.source.name,
                    "batteryLevel" to payload.batteryLevel,
                    "isEnforced" to payload.isEnforced,
                    "enforcementReason" to (payload.enforcementReason ?: ""),
                    "rawNetworkData" to signals,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                deviceRef.collection(SUBCOLLECTION_LOCATIONS).document(locDocId).set(locMap).await()
            }

            if (payload.id > 0L) {
                locationDao.markSynced(listOf(payload.id))
            }
            _cloudSyncErrorFlow.value = null
            true
        } catch (e: Exception) {
            Log.w(TAG, "Firestore sync failed; retained in Room queue: ${e.message}")
            _cloudSyncErrorFlow.value = e.localizedMessage
            false
        }
    }

    override suspend fun syncDeviceStatus(deviceId: String): Boolean {
        val uid = ensureSignedInUid() ?: return false
        val cleanId = deviceId.trim().uppercase()
        if (!DEVICE_ID_REGEX.matches(cleanId)) return false

        return try {
            val deviceRef = firestore.collection(COLLECTION_DEVICES).document(cleanId)
            val existing = deviceRef.get().await()
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val gpsEnabled = lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
            val osLocationEnabled = lm != null &&
                runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
            val enforced = !gpsEnabled || !osLocationEnabled
            val enforcementReason = when {
                !osLocationEnabled -> "LOCATION_DISABLED_OVERRIDE"
                !gpsEnabled -> "GPS_DISABLED_OVERRIDE"
                else -> ""
            }
            val battery = batteryStatusProvider.getBatteryPercentage()

            if (!existing.exists()) {
                val latest = locationDao.getLatestValid()
                val createMap = hashMapOf<String, Any>(
                    "deviceId" to cleanId,
                    "ownerUid" to uid,
                    "latitude" to (latest?.latitude ?: 0.0),
                    "longitude" to (latest?.longitude ?: 0.0),
                    "accuracy" to (latest?.accuracy?.toDouble() ?: 100000.0),
                    "source" to (latest?.source ?: LocationSource.CACHED.name),
                    "batteryLevel" to battery,
                    "isGpsEnabled" to gpsEnabled,
                    "isOsLocationEnabled" to osLocationEnabled,
                    "isEnforced" to enforced,
                    "enforcementReason" to enforcementReason,
                    "isTrackingActive" to true,
                    "signalCount" to 0,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                deviceRef.set(createMap).await()
            } else if (existing.getString("ownerUid") == uid) {
                val statusUpdate = hashMapOf<String, Any>(
                    "batteryLevel" to battery,
                    "isGpsEnabled" to gpsEnabled,
                    "isOsLocationEnabled" to osLocationEnabled,
                    "isEnforced" to enforced,
                    "enforcementReason" to enforcementReason,
                    "isTrackingActive" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                deviceRef.update(statusUpdate).await()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Device status sync failed: ${e.message}")
            false
        }
    }

    override suspend fun sendLocationEnableRequest(targetDeviceId: String): Boolean {
        val uid = ensureSignedInUid() ?: return false
        val cleanId = targetDeviceId.trim().uppercase()
        if (!DEVICE_ID_REGEX.matches(cleanId)) return false

        return try {
            val commandRef = firestore.collection(COLLECTION_DEVICES)
                .document(cleanId)
                .collection(SUBCOLLECTION_COMMANDS)
                .document(COMMAND_LOCATION_ENABLE)

            val payload = hashMapOf<String, Any>(
                "deviceId" to cleanId,
                "commandId" to COMMAND_LOCATION_ENABLE,
                "action" to "ENABLE_LOCATION",
                "status" to "PENDING",
                "requestedByUid" to uid,
                "requestedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            commandRef.set(payload).await()
            _cloudSyncErrorFlow.value = null
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send location enable request: ${e.message}")
            _cloudSyncErrorFlow.value = e.localizedMessage
            false
        }
    }

    override suspend fun acknowledgeLocationEnableRequest(ownDeviceId: String) {
        val uid = ensureSignedInUid() ?: return
        val cleanId = ownDeviceId.trim().uppercase()
        if (!DEVICE_ID_REGEX.matches(cleanId)) return

        runCatching {
            val deviceRef = firestore.collection(COLLECTION_DEVICES).document(cleanId)
            val deviceSnap = deviceRef.get().await()
            if (deviceSnap.getString("ownerUid") != uid) return

            val commandRef = deviceRef.collection(SUBCOLLECTION_COMMANDS).document(COMMAND_LOCATION_ENABLE)
            val cmdSnap = commandRef.get().await()
            if (cmdSnap.exists() && cmdSnap.getString("status") == "PENDING") {
                commandRef.update(
                    mapOf(
                        "status" to "ACKNOWLEDGED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
        }.onFailure {
            Log.w(TAG, "Acknowledge location enable failed: ${it.message}")
        }
    }

    override fun observeLocationEnableRequest(deviceId: String): Flow<Long?> = callbackFlow {
        val cleanId = deviceId.trim().uppercase()
        if (!DEVICE_ID_REGEX.matches(cleanId)) {
            trySend(null)
            close()
            return@callbackFlow
        }

        if (ensureSignedInUid() == null) {
            trySend(null)
            close()
            return@callbackFlow
        }

        val registration = firestore.collection(COLLECTION_DEVICES)
            .document(cleanId)
            .collection(SUBCOLLECTION_COMMANDS)
            .document(COMMAND_LOCATION_ENABLE)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(null)
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists() && snapshot.getString("status") == "PENDING") {
                    val requestedAtMs = snapshot.getTimestamp("requestedAt")?.toDate()?.time
                        ?: System.currentTimeMillis()
                    trySend(requestedAtMs)
                } else {
                    trySend(null)
                }
            }

        awaitClose { registration.remove() }
    }

    override suspend fun syncAllPending(): Int {
        val pending = locationDao.getUnsyncedLocations()
        if (pending.isEmpty()) return 0

        var syncedCount = 0
        for (entity in pending) {
            if (syncLocationToBackend(entity.toDomain())) {
                syncedCount += 1
            } else {
                break
            }
        }
        return syncedCount
    }

    override fun observeLast24Hours(nowMillis: Long): Flow<List<LocationPayload>> {
        val since = nowMillis - 24 * 60 * 60 * 1000L
        return locationDao.observeSince(since).map { list -> list.map { it.toDomain() } }
    }

    override fun observeLatestLocation(): Flow<LocationPayload?> =
        locationDao.observeLatest().map { it?.toDomain() }

    override fun observePendingCount(): Flow<Int> = locationDao.observePendingCount()

    override suspend fun pruneOlderThan(cutoffMillis: Long) {
        locationDao.deleteSyncedOlderThan(cutoffMillis)
    }

    override fun observeRemoteDeviceHealth(childDeviceId: String): Flow<DeviceHealth?> = callbackFlow {
        val cleanId = childDeviceId.trim().uppercase()
        if (!DEVICE_ID_REGEX.matches(cleanId)) {
            trySend(null)
            close()
            return@callbackFlow
        }

        if (ensureSignedInUid() == null) {
            trySend(null)
            close()
            return@callbackFlow
        }

        val registration = firestore.collection(COLLECTION_DEVICES)
            .document(cleanId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    _cloudSyncErrorFlow.value = error.localizedMessage
                    trySend(null)
                    return@addSnapshotListener
                }
                if (snapshot == null || !snapshot.exists()) {
                    trySend(null)
                    return@addSnapshotListener
                }
                val sourceStr = snapshot.getString("source") ?: LocationSource.GPS.name
                val source = runCatching { LocationSource.valueOf(sourceStr) }
                    .getOrDefault(LocationSource.GPS)
                val isGps = snapshot.getBoolean("isGpsEnabled") ?: false
                val isOsLocationOn = snapshot.getBoolean("isOsLocationEnabled") ?: true
                val isActive = snapshot.getBoolean("isTrackingActive") ?: false
                val isEnforced = snapshot.getBoolean("isEnforced")
                    ?: (source == LocationSource.ENFORCED_WIFI || source == LocationSource.ENFORCED_CELL || !isGps || !isOsLocationOn)
                val reason = snapshot.getString("enforcementReason")?.takeIf { it.isNotBlank() }
                val trackingState = when {
                    !isActive -> TrackingState.Idle
                    isEnforced -> TrackingState.EnforcedNetworkMode(reason ?: "GPS_DISABLED_OVERRIDE")
                    source == LocationSource.GPS -> TrackingState.GpsActive
                    else -> TrackingState.NetworkFallback(if (isGps) "Weak GPS lock" else "GPS disabled")
                }

                trySend(
                    DeviceHealth(
                        deviceId = cleanId,
                        batteryLevel = (snapshot.getLong("batteryLevel") ?: 100L).toInt(),
                        isGpsEnabled = isGps,
                        isOsLocationEnabled = isOsLocationOn,
                        isEnforced = isEnforced,
                        enforcementReason = reason,
                        isOnline = true,
                        isServiceRunning = isActive,
                        activeSource = source,
                        trackingState = trackingState,
                        pendingSyncCount = 0
                    )
                )
            }

        awaitClose { registration.remove() }
    }

    override fun observeRemoteLast24Hours(childDeviceId: String): Flow<List<LocationPayload>> = callbackFlow {
        val cleanId = childDeviceId.trim().uppercase()
        if (!DEVICE_ID_REGEX.matches(cleanId)) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        if (ensureSignedInUid() == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        val sinceMillis = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        val registration = firestore.collection(COLLECTION_DEVICES)
            .document(cleanId)
            .collection(SUBCOLLECTION_LOCATIONS)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(50)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    _cloudSyncErrorFlow.value = error.localizedMessage
                    trySend(emptyList())
                    return@addSnapshotListener
                }

                val list = snapshot?.documents.orEmpty().mapIndexedNotNull { idx, doc ->
                    val lat = doc.getDouble("latitude") ?: return@mapIndexedNotNull null
                    val lng = doc.getDouble("longitude") ?: return@mapIndexedNotNull null
                    if (lat == 0.0 && lng == 0.0) return@mapIndexedNotNull null
                    val accuracy = (doc.getDouble("accuracy") ?: 0.0).toFloat()
                    val ts = doc.getLong("timestamp") ?: return@mapIndexedNotNull null
                    if (ts < sinceMillis) return@mapIndexedNotNull null
                    val sourceStr = doc.getString("source") ?: LocationSource.GPS.name
                    val source = runCatching { LocationSource.valueOf(sourceStr) }
                        .getOrDefault(LocationSource.GPS)
                    val battery = (doc.getLong("batteryLevel") ?: 100L).toInt()
                    val enforced = doc.getBoolean("isEnforced")
                        ?: (source == LocationSource.ENFORCED_WIFI || source == LocationSource.ENFORCED_CELL)
                    val reason = doc.getString("enforcementReason")?.takeIf { it.isNotBlank() }
                    @Suppress("UNCHECKED_CAST")
                    val rawMaps = doc.get("rawNetworkData") as? List<Map<String, Any>> ?: emptyList()
                    val signals = rawMaps.mapNotNull { m ->
                        val typeName = m["type"] as? String ?: return@mapNotNull null
                        val type = runCatching { RawNetworkSignal.SignalType.valueOf(typeName) }
                            .getOrNull() ?: return@mapNotNull null
                        RawNetworkSignal(
                            type = type,
                            identifier = m["identifier"] as? String ?: "",
                            signalStrengthDbm = (m["signalStrengthDbm"] as? Number)?.toInt() ?: -80,
                            metadata = m["metadata"] as? String ?: ""
                        )
                    }

                    LocationPayload(
                        id = ts + idx,
                        deviceId = cleanId,
                        latitude = lat,
                        longitude = lng,
                        accuracy = accuracy,
                        timestamp = ts,
                        source = source,
                        batteryLevel = battery,
                        isEnforced = enforced,
                        enforcementReason = reason,
                        rawNetworkData = signals,
                        isSynced = true
                    )
                }
                trySend(list)
            }

        awaitClose { registration.remove() }
    }

    companion object {
        private const val TAG = "FirestoreLocationRepo"
        private const val COLLECTION_DEVICES = "devices"
        private const val SUBCOLLECTION_LOCATIONS = "locations"
        private const val SUBCOLLECTION_COMMANDS = "commands"
        private const val COMMAND_LOCATION_ENABLE = "location_enable"
        private val DEVICE_ID_REGEX = Regex("^SP-[A-Z0-9]{4}-[A-Z0-9]{4}$")
    }
}
