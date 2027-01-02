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
import com.sunflower.pinpic.data.remote.dto.AuthResponse
import com.sunflower.pinpic.data.remote.dto.EmailRequest
import com.sunflower.pinpic.data.remote.dto.GoogleAuthRequest
import com.sunflower.pinpic.data.remote.dto.LoginRequest
import com.sunflower.pinpic.data.remote.dto.RegisterRequest
import com.sunflower.pinpic.data.remote.dto.ResetPasswordRequest
import com.sunflower.pinpic.data.remote.dto.SetUsernameRequest
import com.sunflower.pinpic.data.remote.dto.VerifyEmailRequest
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

    private suspend fun saveSession(data: AuthResponse) {
        val userIdStr = data.userId?.toString()
        dataStoreManager.saveAuthInfo(
            jwt = data.jwt,
            username = data.username,
            email = data.emailId,
            pictureUrl = data.profileUrl,
            userId = userIdStr
        )
        val deviceResult = deviceRepository.getOrRegisterDeviceId(
            jwtToken = data.jwt,
            userId = userIdStr
        )
        if (deviceResult.isNullOrBlank()) {
            Log.w("AuthRepositoryImpl", "Device registration failed after login")
        }
    }

    override suspend fun login(email: String, password: String): Result<Unit> {
        val result = parseResponse {
            api.login(LoginRequest(email.trim(), password))
        }

        return when (result) {
            is Result.Success -> {
                saveSession(result.data)
                Result.Success(Unit)
            }
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun register(name: String, email: String, password: String): Result<String> {
        val result = parseResponse {
            api.register(RegisterRequest(name = name.trim(), email = email.trim(), password = password))
        }
        return when (result) {
            is Result.Success -> Result.Success(
                result.data.message.ifBlank { "Account created. Please check your email for a verification code." }
            )
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun googleSignIn(idTokenString: String): Result<Unit> {
        val result = parseResponse {
            api.googleAuth(GoogleAuthRequest(idTokenString))
        }

        return when (result) {
            is Result.Success -> {
                saveSession(result.data)
                Result.Success(Unit)
            }
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun verifyEmail(email: String, code: String): Result<Unit> {
        val result = parseResponse {
            api.verifyEmail(VerifyEmailRequest(email = email.trim(), code = code.trim()))
        }
        return when (result) {
            is Result.Success -> {
                saveSession(result.data)
                Result.Success(Unit)
            }
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun resendVerification(email: String): Result<String> {
        val result = parseResponse {
            api.resendVerification(EmailRequest(email = email.trim()))
        }
        return when (result) {
            is Result.Success -> Result.Success(
                result.data.message.ifBlank { "Verification code sent." }
            )
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun forgotPassword(email: String): Result<String> {
        val result = parseResponse {
            api.forgotPassword(EmailRequest(email = email.trim()))
        }
        return when (result) {
            is Result.Success -> Result.Success(
                result.data.message.ifBlank { "If an account exists for that email, a reset code has been sent." }
            )
            is Result.Error -> Result.Error(result.message)
        }
    }

    override suspend fun resetPassword(email: String, code: String, newPassword: String): Result<String> {
        val result = parseResponse {
            api.resetPassword(
                ResetPasswordRequest(
                    email = email.trim(),
                    code = code.trim(),
                    newPassword = newPassword
                )
            )
        }
        return when (result) {
            is Result.Success -> Result.Success(
                result.data.message.ifBlank { "Password reset successfully." }
            )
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
