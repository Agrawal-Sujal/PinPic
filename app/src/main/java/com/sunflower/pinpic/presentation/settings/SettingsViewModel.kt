package com.sunflower.pinpic.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.domain.repository.AuthRepository
import com.sunflower.pinpic.domain.repository.UserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface SettingsSideEffect {
    data object NavigateToLogin : SettingsSideEffect
}

data class SettingsUiState(
    val showLogoutConfirmation: Boolean = false,
    val isLoggingOut: Boolean = false,
    val showDeleteAccountConfirmation: Boolean = false,
    val isDeletingAccount: Boolean = false,
    val deleteError: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val dataStoreManager: DataStoreManager,
    private val authRepository: AuthRepository,
    private val userRepository: UserRepository
) : ViewModel() {

    private val _themeMode = MutableStateFlow("LIGHT")
    val themeMode: StateFlow<String> = _themeMode

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _sideEffect = Channel<SettingsSideEffect>(Channel.BUFFERED)
    val sideEffect = _sideEffect.receiveAsFlow()

    init {
        viewModelScope.launch {
            dataStoreManager.themeModeFlow.collect { mode ->
                _themeMode.value = mode ?: "LIGHT"
            }
        }
    }

    fun updateThemeMode(mode: String) {
        viewModelScope.launch {
            dataStoreManager.saveThemeMode(mode)
        }
    }

    fun requestLogoutConfirmation() {
        if (_uiState.value.isLoggingOut || _uiState.value.isDeletingAccount) return
        _uiState.update { it.copy(showLogoutConfirmation = true) }
    }

    fun dismissLogoutConfirmation() {
        if (_uiState.value.isLoggingOut) return
        _uiState.update { it.copy(showLogoutConfirmation = false) }
    }

    fun confirmLogout() {
        if (_uiState.value.isLoggingOut || _uiState.value.isDeletingAccount) return
        _uiState.update { it.copy(showLogoutConfirmation = false, isLoggingOut = true) }
        viewModelScope.launch {
            authRepository.logout()
            _uiState.update { it.copy(isLoggingOut = false) }
            _sideEffect.send(SettingsSideEffect.NavigateToLogin)
        }
    }

    fun requestDeleteAccountConfirmation() {
        if (_uiState.value.isLoggingOut || _uiState.value.isDeletingAccount) return
        _uiState.update { it.copy(showDeleteAccountConfirmation = true, deleteError = null) }
    }

    fun dismissDeleteAccountConfirmation() {
        if (_uiState.value.isDeletingAccount) return
        _uiState.update { it.copy(showDeleteAccountConfirmation = false, deleteError = null) }
    }

    fun confirmDeleteAccount() {
        if (_uiState.value.isLoggingOut || _uiState.value.isDeletingAccount) return
        _uiState.update { it.copy(isDeletingAccount = true, deleteError = null) }
        viewModelScope.launch {
            when (val result = userRepository.deleteAccount()) {
                is Result.Success -> {
                    authRepository.logout()
                    _uiState.update {
                        it.copy(
                            showDeleteAccountConfirmation = false,
                            isDeletingAccount = false
                        )
                    }
                    _sideEffect.send(SettingsSideEffect.NavigateToLogin)
                }
                is Result.Error -> {
                    _uiState.update {
                        it.copy(
                            isDeletingAccount = false,
                            deleteError = result.message.ifBlank { "Failed to delete account. Please try again." }
                        )
                    }
                }
            }
        }
    }
}
