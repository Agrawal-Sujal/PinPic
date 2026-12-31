package com.sunflower.pinpic.data.repository

import android.content.Context
import android.os.Environment
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.AppDatabase
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.data.remote.api.AuthApi
import com.sunflower.pinpic.data.remote.dto.GoogleAuthRequest
import com.sunflower.pinpic.data.remote.dto.LoginRequest
import com.sunflower.pinpic.data.remote.dto.RegisterRequest
import com.sunflower.pinpic.data.remote.dto.SetUsernameRequest
import com.sunflower.pinpic.data.remote.parseResponse
import com.sunflower.pinpic.domain.map.MapClusteringSystem
import com.sunflower.pinpic.domain.repository.AuthRepository
import com.sunflower.pinpic.domain.repository.DeviceRepository
import com.sunflower.pinpic.worker.SyncScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

class AuthRepositoryImpl @Inject constructor(
    private val api: AuthApi,
    private val dataStoreManager: DataStoreManager,
    private val deviceRepository: DeviceRepository,
    private val appDatabase: AppDatabase,
    private val syncScheduler: SyncScheduler,
    private val mapClusteringSystem: MapClusteringSystem,
    @ApplicationContext private val context: Context
) : AuthRepository {

    override suspend fun login(email: String, password: String): Result<Unit> {
        val result = parseResponse {
            api.login(LoginRequest(email, password))
        }

       return when (result) {
            is Result.Success -> {
                val userIdStr = result.data.userId?.toString()
                dataStoreManager.saveAuthInfo(
                    jwt = result.data.jwt,
                    username = result.data.username,
                    email = result.data.emailId,
                    pictureUrl = result.data.profileUrl,
                    userId = userIdStr
                )
                // If we don't have the device ID, trigger the request to get it and store it in DataStore
                val deviceResult = deviceRepository.getOrRegisterDeviceId(
                    jwtToken = result.data.jwt,
                    userId = userIdStr
                )
                if (deviceResult.isNullOrBlank()) {
                    Log.w("AuthRepositoryImpl", "Device registration failed after login")
                }
                Result.Success(Unit)
            }
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun register(email: String, password: String): Result<Unit> {
        return parseResponse {
            api.register(RegisterRequest(email, password))
        }
    }

    override suspend fun googleSignIn(idTokenString: String): Result<Unit> {
        val result = parseResponse {
            api.googleAuth(GoogleAuthRequest(idTokenString))
        }

        return when (result) {
            is Result.Success -> {
                val userIdStr = result.data.userId?.toString()
                dataStoreManager.saveAuthInfo(
                    jwt = result.data.jwt,
                    username = result.data.username,
                    email = result.data.emailId,
                    pictureUrl = result.data.profileUrl,
                    userId = userIdStr
                )
                // If we don't have the device ID, trigger the request to get it and store it in DataStore
                val deviceResult = deviceRepository.getOrRegisterDeviceId(
                    jwtToken = result.data.jwt,
                    userId = userIdStr
                )
                if (deviceResult.isNullOrBlank()) {
                    Log.w("AuthRepositoryImpl", "Device registration failed after login")
                }
                Result.Success(Unit)
            }
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun setUsername(username: String): Result<Unit> {
        val jwt = dataStoreManager.jwtTokenFlow.firstOrNull()
            ?: return Result.Error("Authentication required")

        val result = parseResponse {
            api.setUsername("Bearer $jwt", SetUsernameRequest(username))
        }

        return when (result) {
            is Result.Success -> {
                // Update username in DataStore
                dataStoreManager.saveAuthInfo(
                    username = username
                )
                Result.Success(Unit)
            }
            is Result.Error -> Result.Error(result.message)
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    override suspend fun logout(): Result<Unit> = withContext(Dispatchers.IO) {
        // 1. Cancel any queued or in-progress background sync work
        try {
            syncScheduler.cancelSync()
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to cancel sync work on logout", e)
        }

        // 2. Clear all tables in local Room database
        try {
            appDatabase.clearAllTables()
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to clear Room database on logout", e)
        }

        // 3. Delete locally saved photo files and thumbnails
        try {
            context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)?.let { dir ->
                if (dir.exists()) dir.listFiles()?.forEach { it.deleteRecursively() }
            }
            val previewsDir = File(context.filesDir, "previews")
            if (previewsDir.exists()) {
                previewsDir.listFiles()?.forEach { it.deleteRecursively() }
            }
            val thumbnailsDir = File(context.filesDir, "thumbnails")
            if (thumbnailsDir.exists()) {
                thumbnailsDir.listFiles()?.forEach { it.deleteRecursively() }
            }
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to clear local media files on logout", e)
        }

        // 3b. Clear in-memory map cluster index
        try {
            mapClusteringSystem.clear()
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to clear map clustering index on logout", e)
        }

        // 4. Clear Coil image caches
        try {
            context.imageLoader.memoryCache?.clear()
            context.imageLoader.diskCache?.clear()
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to clear Coil cache on logout", e)
        }

        // 5. Clear Google Credential Manager state
        try {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to clear credential state on logout", e)
        }

        // 6. Clear DataStore auth and sync state
        dataStoreManager.clearAuthInfo()

        Result.Success(Unit)
    }
}
