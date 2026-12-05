package com.safepath.app.data.local.converter

import androidx.room.TypeConverter
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal

class LocationConverters {
    private val gson = Gson()

    @TypeConverter
    fun fromSource(source: LocationSource): String = source.name

    @TypeConverter
    fun toSource(value: String): LocationSource =
        runCatching { LocationSource.valueOf(value) }.getOrDefault(LocationSource.GPS)

    @TypeConverter
    fun fromSignals(signals: List<RawNetworkSignal>): String = gson.toJson(signals)

    @TypeConverter
    fun toSignals(json: String): List<RawNetworkSignal> {
        if (json.isBlank()) return emptyList()
        val type = object : TypeToken<List<RawNetworkSignal>>() {}.type
        return runCatching { gson.fromJson<List<RawNetworkSignal>>(json, type) }.getOrDefault(emptyList())
    }
}
