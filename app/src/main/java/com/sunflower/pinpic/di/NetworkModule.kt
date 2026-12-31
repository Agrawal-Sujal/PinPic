package com.sunflower.pinpic.di

import com.sunflower.pinpic.BuildConfig
import com.sunflower.pinpic.data.remote.api.AuthApi
import com.sunflower.pinpic.data.remote.api.DeviceApi
import com.sunflower.pinpic.data.remote.api.LocationApi
import com.sunflower.pinpic.data.remote.api.PhotoApi
import com.sunflower.pinpic.data.remote.api.S3Api
import com.sunflower.pinpic.data.remote.api.SyncApi
import com.sunflower.pinpic.data.remote.api.UserApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    // Placeholder BASE_URL
    private const val BASE_URL = "http://10.0.2.2:8081/api/"
//    private const val BASE_URL = "https://pinpic.sujalagrawal.in/api/"
//    private const val BASE_URL = "http://10.17.16.125:8080/api/"

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .apply {
                if (BuildConfig.DEBUG) {
                    val loggingInterceptor = HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                        redactHeader("Authorization")
                    }
                    addInterceptor(loggingInterceptor)
                }
            }.build()
    }

    @Provides
    @Singleton
    @Named("MediaOkHttpClient")
    fun provideMediaOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    @Named("AuthRetrofit")
    fun provideRetrofit(okHttpClient: OkHttpClient, json: Json): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    @Named("S3Retrofit")
    fun provideS3Retrofit(@Named("MediaOkHttpClient") mediaOkHttpClient: OkHttpClient, json: Json): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(mediaOkHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    fun provideAuthApi(@Named("AuthRetrofit") retrofit: Retrofit): AuthApi {
        return retrofit.create(AuthApi::class.java)
    }

    @Provides
    @Singleton
    fun provideUserApi(@Named("AuthRetrofit") retrofit: Retrofit): UserApi {
        return retrofit.create(UserApi::class.java)
    }

    @Provides
    @Singleton
    fun provideS3Api(@Named("S3Retrofit") retrofit: Retrofit): S3Api {
        return retrofit.create(S3Api::class.java)
    }

    @Provides
    @Singleton
    fun provideDeviceApi(@Named("AuthRetrofit") retrofit: Retrofit): DeviceApi {
        return retrofit.create(DeviceApi::class.java)
    }

    @Provides
    @Singleton
    fun providePhotoApi(@Named("AuthRetrofit") retrofit: Retrofit): PhotoApi {
        return retrofit.create(PhotoApi::class.java)
    }

    @Provides
    @Singleton
    fun provideSyncApi(@Named("AuthRetrofit") retrofit: Retrofit): SyncApi {
        return retrofit.create(SyncApi::class.java)
    }

    @Provides
    @Singleton
    fun provideLocationApi(@Named("AuthRetrofit") retrofit: Retrofit): LocationApi {
        return retrofit.create(LocationApi::class.java)
    }
}
