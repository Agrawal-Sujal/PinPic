package com.sunflower.pinpic.domain.repository

import com.sunflower.pinpic.common.Result

interface AuthRepository {
    suspend fun login(email: String, password: String): Result<Unit>
    suspend fun register(name: String, email: String, password: String): Result<String>
    suspend fun googleSignIn(idTokenString: String): Result<Unit>
    suspend fun verifyEmail(email: String, code: String): Result<Unit>
    suspend fun resendVerification(email: String): Result<String>
    suspend fun forgotPassword(email: String): Result<String>
    suspend fun resetPassword(email: String, code: String, newPassword: String): Result<String>
    suspend fun setUsername(username: String): Result<Unit>
    suspend fun logout(): Result<Unit>
}
