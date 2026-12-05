package com.safepath.app.di

import android.content.Context
import androidx.room.Room
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.safepath.app.data.local.SafePathDatabase
import com.safepath.app.data.local.dao.LocationDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SafePathDatabase =
        Room.databaseBuilder(context, SafePathDatabase::class.java, "safepath.db")
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    fun provideLocationDao(db: SafePathDatabase): LocationDao = db.locationDao()

    @Provides
    @Singleton
    fun provideFusedLocationClient(@ApplicationContext context: Context): FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)
}
