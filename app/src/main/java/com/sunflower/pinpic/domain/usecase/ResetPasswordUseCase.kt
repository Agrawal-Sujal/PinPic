package com.sunflower.pinpic.domain.usecase

import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.domain.repository.AuthRepository
import javax.inject.Inject

class ResetPasswordUseCase @Inject constructor(
    private val repository: AuthRepository
) {
    suspend operator fun invoke(email: String, code: String, newPassword: String): Result<String> {
        if (email.isBlank()) {
            return Result.Error("Email cannot be empty")
        }
        val cleanCode = code.trim()
        if (cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            return Result.Error("Please enter the 6-digit reset code")
        }
        if (newPassword.length < 8) {
            return Result.Error("Password must be at least 8 characters")
        }
        return repository.resetPassword(email, cleanCode, newPassword)
    }
}
