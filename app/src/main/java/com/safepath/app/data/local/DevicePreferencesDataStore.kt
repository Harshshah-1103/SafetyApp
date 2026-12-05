package com.safepath.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.safepath.app.BuildConfig
import com.safepath.app.domain.repository.DevicePreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.safePathDataStore: DataStore<Preferences> by preferencesDataStore("safepath_prefs")

@Singleton
class DevicePreferencesDataStore @Inject constructor(
    @ApplicationContext private val context: Context
) : DevicePreferencesRepository {

    private object Keys {
        val DEVICE_ID = stringPreferencesKey("device_id")
        val PAIRED_CHILD_DEVICE_ID = stringPreferencesKey("paired_child_device_id")
        val TRACKING_ENABLED = booleanPreferencesKey("tracking_enabled")
        val PRIVACY_MODE_ENABLED = booleanPreferencesKey("privacy_mode_enabled")
        val GEOLOCATION_API_KEY = stringPreferencesKey("geolocation_api_key")
    }

    override val deviceIdFlow: Flow<String> =
        context.safePathDataStore.data.map { it[Keys.DEVICE_ID] ?: "" }

    override val pairedChildDeviceIdFlow: Flow<String> =
        context.safePathDataStore.data.map { it[Keys.PAIRED_CHILD_DEVICE_ID] ?: "" }

    override val isTrackingEnabledFlow: Flow<Boolean> =
        context.safePathDataStore.data.map { it[Keys.TRACKING_ENABLED] ?: false }

    override val isPrivacyModeEnabledFlow: Flow<Boolean> =
        context.safePathDataStore.data.map { it[Keys.PRIVACY_MODE_ENABLED] ?: false }

    override val geolocationApiKeyFlow: Flow<String> =
        context.safePathDataStore.data.map {
            val saved = it[Keys.GEOLOCATION_API_KEY]?.trim().orEmpty()
            saved.ifBlank { BuildConfig.MAPS_GEOLOCATION_API_KEY }
        }

    override suspend fun getOrGenerateDeviceId(): String {
        val existing = context.safePathDataStore.data.first()[Keys.DEVICE_ID]
        return if (!existing.isNullOrBlank()) existing else regenerateDeviceId()
    }

    override suspend fun regenerateDeviceId(): String {
        val raw = UUID.randomUUID().toString().uppercase().replace("-", "")
        val newId = "SP-${raw.substring(0, 4)}-${raw.substring(4, 8)}"
        context.safePathDataStore.edit { it[Keys.DEVICE_ID] = newId }
        return newId
    }

    override suspend fun setPairedChildDeviceId(deviceId: String) {
        val normalized = deviceId.trim().uppercase()
        context.safePathDataStore.edit { it[Keys.PAIRED_CHILD_DEVICE_ID] = normalized }
    }

    override suspend fun setTrackingEnabled(enabled: Boolean) {
        context.safePathDataStore.edit { it[Keys.TRACKING_ENABLED] = enabled }
    }

    override suspend fun setPrivacyModeEnabled(enabled: Boolean) {
        context.safePathDataStore.edit { it[Keys.PRIVACY_MODE_ENABLED] = enabled }
    }

    override suspend fun setGeolocationApiKey(apiKey: String) {
        context.safePathDataStore.edit { it[Keys.GEOLOCATION_API_KEY] = apiKey.trim() }
    }

    override suspend fun getEffectiveGeolocationApiKey(): String {
        val saved = context.safePathDataStore.data.first()[Keys.GEOLOCATION_API_KEY]?.trim().orEmpty()
        return saved.ifBlank { BuildConfig.MAPS_GEOLOCATION_API_KEY }
    }

    override suspend fun isTrackingEnabledSnapshot(): Boolean =
        context.safePathDataStore.data.first()[Keys.TRACKING_ENABLED] ?: false
}
