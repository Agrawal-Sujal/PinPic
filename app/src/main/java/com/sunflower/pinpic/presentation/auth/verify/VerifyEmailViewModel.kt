package com.sunflower.pinpic.presentation.auth.verify

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.domain.usecase.ResendVerificationUseCase
import com.sunflower.pinpic.domain.usecase.VerifyEmailUseCase
import com.sunflower.pinpic.presentation.auth.AuthSideEffect
import com.sunflower.pinpic.presentation.common.SnackbarController
import com.sunflower.pinpic.worker.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class VerifyEmailUiState(
    val emailText: String = "",
    val codeText: String = "",
    val isLoading: Boolean = false,
    val isResending: Boolean = false,
    val cooldownSeconds: Int = 0
)

@HiltViewModel
class VerifyEmailViewModel @Inject constructor(
    private val verifyEmailUseCase: VerifyEmailUseCase,
    private val resendVerificationUseCase: ResendVerificationUseCase,
    private val dataStoreManager: DataStoreManager,
    private val syncScheduler: SyncScheduler
) : ViewModel() {

    private val _uiState = MutableStateFlow(VerifyEmailUiState())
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

    fun verifyEmail() {
        val email = _uiState.value.emailText.trim()
        val code = _uiState.value.codeText.trim()
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = verifyEmailUseCase(email, code)
            _uiState.update { it.copy(isLoading = false) }
            when (result) {
                is Result.Success -> {
                    syncScheduler.scheduleSync()
                    SnackbarController.sendEvent("Email verified! Welcome to PinPic.")
                    val username = dataStoreManager.usernameFlow.firstOrNull()
                    if (username.isNullOrEmpty()) {
                        _sideEffect.send(AuthSideEffect.NavigateToUsernameSetup)
                    } else {
                        _sideEffect.send(AuthSideEffect.NavigateToHome)
                    }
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
            val result = resendVerificationUseCase(email)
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
