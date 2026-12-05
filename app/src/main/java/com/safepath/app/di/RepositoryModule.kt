package com.safepath.app.di

import com.safepath.app.data.local.DevicePreferencesDataStore
import com.safepath.app.data.repository.FirestoreLocationRepository
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.domain.repository.LocationRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds
    @Singleton
    abstract fun bindLocationRepository(impl: FirestoreLocationRepository): LocationRepository

    @Binds
    @Singleton
    abstract fun bindPreferencesRepository(impl: DevicePreferencesDataStore): DevicePreferencesRepository
}
