package com.safepath.app.di

import com.safepath.app.data.remote.MockSafePathInterceptor
import com.safepath.app.data.remote.api.BeaconDbApiService
import com.safepath.app.data.remote.api.GoogleGeolocationApiService
import com.safepath.app.data.remote.api.IpGeolocationApiService
import com.safepath.app.data.remote.api.SafePathApiService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
        .addInterceptor(MockSafePathInterceptor())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideRetrofit(client: OkHttpClient): Retrofit = Retrofit.Builder()
        .baseUrl("https://api.safepath.local/")
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    @Provides
    @Singleton
    fun provideApiService(retrofit: Retrofit): SafePathApiService =
        retrofit.create(SafePathApiService::class.java)

    @Provides
    @Singleton
    fun provideBeaconDbApiService(client: OkHttpClient): BeaconDbApiService =
        Retrofit.Builder()
            .baseUrl("https://api.beacondb.net/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(BeaconDbApiService::class.java)

    @Provides
    @Singleton
    fun provideIpGeolocationApiService(client: OkHttpClient): IpGeolocationApiService =
        Retrofit.Builder()
            .baseUrl("https://ipwho.is/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(IpGeolocationApiService::class.java)

    @Provides
    @Singleton
    fun provideGoogleGeolocationApiService(client: OkHttpClient): GoogleGeolocationApiService =
        Retrofit.Builder()
            .baseUrl("https://www.googleapis.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GoogleGeolocationApiService::class.java)
}
