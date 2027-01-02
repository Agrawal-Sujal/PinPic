package com.sunflower.pinpic.presentation.auth.forgot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.domain.usecase.ForgotPasswordUseCase
import com.sunflower.pinpic.domain.usecase.ResetPasswordUseCase
import com.sunflower.pinpic.presentation.auth.AuthSideEffect
import com.sunflower.pinpic.presentation.common.SnackbarController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ForgotPasswordUiState(
    val emailText: String = "",
    val codeText: String = "",
    val newPasswordText: String = "",
    val confirmPasswordText: String = "",
    val isPasswordVisible: Boolean = false,
    val isCodeSent: Boolean = false,
    val isLoading: Boolean = false,
    val isResending: Boolean = false,
    val cooldownSeconds: Int = 0
)

@HiltViewModel
class ForgotPasswordViewModel @Inject constructor(
    private val forgotPasswordUseCase: ForgotPasswordUseCase,
    private val resetPasswordUseCase: ResetPasswordUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow(ForgotPasswordUiState())
    val uiState = _uiState.asStateFlow()

    private val _sideEffect = Channel<AuthSideEffect>()
    val sideEffect = _sideEffect.receiveAsFlow()

    private var cooldownJob: Job? = null

    fun setInitialEmail(email: String) {
        if (_uiState.value.emailText.isBlank() && email.isNotBlank()) {
            _uiState.update { it.copy(emailText = email) }
        }
    }

    fun onEmailChanged(email: String) {
        _uiState.update { it.copy(emailText = email) }
    }

    fun onCodeChanged(code: String) {
        val digitsOnly = code.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(codeText = digitsOnly) }
    }

    fun onNewPasswordChanged(password: String) {
        _uiState.update { it.copy(newPasswordText = password) }
    }

    fun onConfirmPasswordChanged(password: String) {
        _uiState.update { it.copy(confirmPasswordText = password) }
    }

    fun togglePasswordVisibility() {
        _uiState.update { it.copy(isPasswordVisible = !it.isPasswordVisible) }
    }

    fun sendResetCode() {
        val email = _uiState.value.emailText.trim()
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = forgotPasswordUseCase(email)
            _uiState.update { it.copy(isLoading = false) }
            when (result) {
                is Result.Success -> {
                    _uiState.update { it.copy(isCodeSent = true) }
                    SnackbarController.sendEvent(result.data)
                    startCooldown()
                }
                is Result.Error -> {
                    SnackbarController.sendEvent(result.message)
                }
            }
        }
    }

    fun resendCode() {
        if (_uiState.value.cooldownSeconds > 0 || _uiState.value.isResending) return
        val email = _uiState.value.emailText.trim()
        _uiState.update { it.copy(isResending = true) }
        viewModelScope.launch {
            val result = forgotPasswordUseCase(email)
            _uiState.update { it.copy(isResending = false) }
            when (result) {
                is Result.Success -> {
                    SnackbarController.sendEvent(result.data)
                    startCooldown()
                }
                is Result.Error -> {
                    SnackbarController.sendEvent(result.message)
                }
            }
        }
    }

    fun resetPassword() {
        val state = _uiState.value
        if (state.newPasswordText != state.confirmPasswordText) {
            viewModelScope.launch { SnackbarController.sendEvent("Passwords do not match") }
            return
        }
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = resetPasswordUseCase(
                email = state.emailText.trim(),
                code = state.codeText.trim(),
                newPassword = state.newPasswordText
            )
            _uiState.update { it.copy(isLoading = false) }
            when (result) {
                is Result.Success -> {
                    SnackbarController.sendEvent(result.data)
                    _sideEffect.send(AuthSideEffect.NavigateToLogin)
                }
                is Result.Error -> {
                    SnackbarController.sendEvent(result.message)
                }
            }
        }
    }

    private fun startCooldown() {
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            for (seconds in 60 downTo 1) {
                _uiState.update { it.copy(cooldownSeconds = seconds) }
                delay(1000L)
            }
            _uiState.update { it.copy(cooldownSeconds = 0) }
        }
    }
}
