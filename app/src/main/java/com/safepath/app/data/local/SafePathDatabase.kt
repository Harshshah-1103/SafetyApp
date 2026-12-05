package com.safepath.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.safepath.app.data.local.converter.LocationConverters
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.data.local.entity.LocationEntity

@Database(entities = [LocationEntity::class], version = 2, exportSchema = false)
@TypeConverters(LocationConverters::class)
abstract class SafePathDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
}
