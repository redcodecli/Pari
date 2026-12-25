package com.pari.assistant.core.di

import android.content.Context
import androidx.room.Room
import com.pari.assistant.core.config.PariConstants
import com.pari.assistant.core.memory.MemoryDao
import com.pari.assistant.core.memory.PariDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Required for long-lived WebSockets
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(PariConstants.KEEPALIVE_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PariDatabase =
        Room.databaseBuilder(context, PariDatabase::class.java, "pari_memory.db")
            .fallbackToDestructiveMigration(dropAllTables = false)
            .build()

    @Provides
    fun provideMemoryDao(db: PariDatabase): MemoryDao = db.memoryDao()
}
