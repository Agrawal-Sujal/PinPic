package com.sunflower.pinpic.domain.usecase

import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.domain.repository.AuthRepository
import javax.inject.Inject

class RegisterUseCase @Inject constructor(
    private val repository: AuthRepository
) {
    suspend operator fun invoke(name: String, email: String, password: String): Result<String> {
        if (name.isBlank()) {
            return Result.Error("Name cannot be empty")
        }
        if (email.isBlank() || password.isBlank()) {
            return Result.Error("Email and password cannot be empty")
        }
        if (password.length < 8) {
            return Result.Error("Password must be at least 8 characters")
        }
        return repository.register(name, email, password)
    }
}
