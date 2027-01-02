package com.sunflower.pinpic.data.remote.api

import com.sunflower.pinpic.data.remote.dto.AuthResponse
import com.sunflower.pinpic.data.remote.dto.EmailRequest
import com.sunflower.pinpic.data.remote.dto.GoogleAuthRequest
import com.sunflower.pinpic.data.remote.dto.LoginRequest
import com.sunflower.pinpic.data.remote.dto.MessageResponse
import com.sunflower.pinpic.data.remote.dto.RegisterRequest
import com.sunflower.pinpic.data.remote.dto.ResetPasswordRequest
import com.sunflower.pinpic.data.remote.dto.SetUsernameRequest
import com.sunflower.pinpic.data.remote.dto.VerifyEmailRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST

interface AuthApi {
    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequest): Response<MessageResponse>

    @POST("auth/google")
    suspend fun googleAuth(@Body request: GoogleAuthRequest): Response<AuthResponse>

    @POST("auth/verify-email")
    suspend fun verifyEmail(@Body request: VerifyEmailRequest): Response<AuthResponse>

    @POST("auth/resend-verification")
    suspend fun resendVerification(@Body request: EmailRequest): Response<MessageResponse>

    @POST("auth/forgot-password")
    suspend fun forgotPassword(@Body request: EmailRequest): Response<MessageResponse>

    @POST("auth/reset-password")
    suspend fun resetPassword(@Body request: ResetPasswordRequest): Response<MessageResponse>

    @PATCH("users/username")
    suspend fun setUsername(
        @Header("Authorization") bearerToken: String,
        @Body request: SetUsernameRequest
    ): Response<Unit>
}
