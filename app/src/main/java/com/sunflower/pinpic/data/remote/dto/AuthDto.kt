package com.sunflower.pinpic.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(
    val email: String,
    val password: String
)

@Serializable
data class RegisterRequest(
    val name: String? = null,
    val email: String,
    val password: String
)

@Serializable
data class GoogleAuthRequest(
    val idTokenString: String
)

@Serializable
data class EmailRequest(
    val email: String
)

@Serializable
data class VerifyEmailRequest(
    val email: String,
    val code: String
)

@Serializable
data class ResetPasswordRequest(
    val email: String,
    val code: String,
    val newPassword: String
)

@Serializable
data class MessageResponse(
    val message: String = ""
)

@Serializable
data class SetUsernameRequest(
    val username: String
)

@Serializable
data class AuthResponse(
    val jwt: String = "",
    val username: String? = null,
    val userId: Long? = null,
    val profileUrl: String? = null,
    val emailId: String = ""
)

@Serializable
data class ErrorResponse(
    val error: String
)
