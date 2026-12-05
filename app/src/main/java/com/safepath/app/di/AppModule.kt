package com.safepath.app.di

import android.content.Context
import androidx.room.Room
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.safepath.app.data.local.SafePathDatabase
import com.safepath.app.data.local.dao.FingerprintDao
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

    private const val FIREBASE_PROJECT_ID = "aerial-totality-mbcxw"
    private const val FIREBASE_APP_ID = "1:417632669:web:c53642427b6e0192a81f74"
    private const val FIREBASE_API_KEY = "AIzaSyA86VugezgHlyY9r-stFfDIKx6mqXQRlrU"
    private const val FIRESTORE_DATABASE_ID = "ai-studio-5bed17a7-cf25-496f-9535-3c377b1a80ed"

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SafePathDatabase =
        Room.databaseBuilder(context, SafePathDatabase::class.java, "safepath.db")
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    fun provideLocationDao(db: SafePathDatabase): LocationDao = db.locationDao()

    @Provides
    fun provideFingerprintDao(db: SafePathDatabase): FingerprintDao = db.fingerprintDao()

    @Provides
    @Singleton
    fun provideFusedLocationClient(@ApplicationContext context: Context): FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    @Provides
    @Singleton
    fun provideFirebaseApp(@ApplicationContext context: Context): FirebaseApp {
        val existing = FirebaseApp.getApps(context).firstOrNull { it.name == "SafePathFirebase" }
        if (existing != null) return existing
        val options = FirebaseOptions.Builder()
            .setProjectId(FIREBASE_PROJECT_ID)
            .setApplicationId(FIREBASE_APP_ID)
            .setApiKey(FIREBASE_API_KEY)
            .build()
        return FirebaseApp.initializeApp(context, options, "SafePathFirebase")
    }

    @Provides
    @Singleton
    fun provideFirebaseAuth(firebaseApp: FirebaseApp): FirebaseAuth =
        FirebaseAuth.getInstance(firebaseApp)

    @Provides
    @Singleton
    fun provideFirebaseFirestore(firebaseApp: FirebaseApp): FirebaseFirestore =
        FirebaseFirestore.getInstance(firebaseApp, FIRESTORE_DATABASE_ID)
}
