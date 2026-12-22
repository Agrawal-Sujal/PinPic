package com.sunflower.pinpic.presentation.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.data.remote.api.UserApi
import com.sunflower.pinpic.data.remote.dto.UserProfileResponse
import com.sunflower.pinpic.domain.repository.AuthRepository
import com.sunflower.pinpic.domain.repository.UserRepository
import com.sunflower.pinpic.presentation.profile.components.FollowListType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ProfileSideEffect {
    data object NavigateToLogin : ProfileSideEffect
}

data class ProfileUiState(
    val userId: String = "",
    val fullName: String = "",
    val email: String = "",
    val mobileNumber: String = "",
    val pictureUrl: String = "",
    val username: String = "",
    val followerCount: Int = 0,
    val followingCount: Int = 0,
    val followListType: FollowListType? = null,
    val followListUsers: List<UserProfileResponse> = emptyList(),
    val isFollowListLoading: Boolean = false,
    val followListError: String? = null,
    val showLogoutConfirmation: Boolean = false,
    val isLoggingOut: Boolean = false
)

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val dataStoreManager: DataStoreManager,
    private val userApi: UserApi,
    private val userRepository: UserRepository,
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

    private val _sideEffect = Channel<ProfileSideEffect>(Channel.BUFFERED)
    val sideEffect = _sideEffect.receiveAsFlow()

    private val _networkStats = MutableStateFlow(Pair(0, 0))

    init {
        viewModelScope.launch {
            combine(
                combine(
                    dataStoreManager.fullNameFlow,
                    dataStoreManager.emailFlow,
                    dataStoreManager.mobileNumberFlow
                ) { f, e, m -> Triple(f, e, m) },
                dataStoreManager.pictureUrlFlow,
                dataStoreManager.usernameFlow,
                dataStoreManager.userIdFlow,
                _networkStats
            ) { triple, pictureUrl, username, userId, stats ->
                val (fullName, email, mobileNumber) = triple
                Triple(triple, Pair(pictureUrl, username), Pair(userId, stats))
            }.collect { (triple, picUser, idStats) ->
                val (fullName, email, mobileNumber) = triple
                val (pictureUrl, username) = picUser
                val (userId, stats) = idStats
                _uiState.update { current ->
                    current.copy(
                        userId = userId ?: current.userId,
                        fullName = fullName ?: "Name",
                        email = email ?: "email@example.com",
                        mobileNumber = mobileNumber ?: "",
                        pictureUrl = pictureUrl ?: "",
                        username = username ?: "username",
                        followerCount = stats.first,
                        followingCount = stats.second
                    )
                }
            }
        }
        fetchProfile()
    }

    fun openFollowList(type: FollowListType) {
        val targetUserId = _uiState.value.userId
        if (targetUserId.isBlank()) return
        _uiState.update {
            it.copy(
                followListType = type,
                followListUsers = emptyList(),
                isFollowListLoading = true,
                followListError = null
            )
        }
        viewModelScope.launch {
            val result = when (type) {
                FollowListType.FOLLOWERS -> userRepository.getFollowers(targetUserId)
                FollowListType.FOLLOWING -> userRepository.getFollowings(targetUserId)
            }
            when (result) {
                is Result.Success -> _uiState.update {
                    it.copy(followListUsers = result.data, isFollowListLoading = false)
                }
                is Result.Error -> _uiState.update {
                    it.copy(followListError = result.message, isFollowListLoading = false)
                }
            }
        }
    }

    fun closeFollowList() {
        _uiState.update { it.copy(followListType = null, followListError = null) }
    }

    fun toggleFollowInList(target: UserProfileResponse) {
        val wasFollowing = target.isFollowing
        _uiState.update { state ->
            state.copy(
                followListUsers = state.followListUsers.map {
                    if (it.id == target.id) it.copy(isFollowing = !wasFollowing) else it
                },
                followingCount = if (!wasFollowing) state.followingCount + 1 else maxOf(0, state.followingCount - 1)
            )
        }
        viewModelScope.launch {
            val result = if (wasFollowing) {
                userRepository.unfollowUser(target.id.toString())
            } else {
                userRepository.followUser(target.id.toString())
            }
            if (result is Result.Error) {
                _uiState.update { state ->
                    state.copy(
                        followListUsers = state.followListUsers.map {
                            if (it.id == target.id) it.copy(isFollowing = wasFollowing) else it
                        },
                        followingCount = if (wasFollowing) state.followingCount + 1 else maxOf(0, state.followingCount - 1)
                    )
                }
            }
        }
    }

    private fun fetchProfile() {
        viewModelScope.launch {
            try {
                val token = dataStoreManager.jwtTokenFlow.first()
                if (token != null) {
                    val response = userApi.getProfile("Bearer $token")
                    if (response.isSuccessful) {
                        response.body()?.let { profile ->
                            dataStoreManager.updateProfileInfo(
                                fullName = profile.name ?: fullNameFlowValue(),
                                email = profile.email,
                                mobileNumber = profile.mobileNumber ?: mobileNumberFlowValue(),
                                pictureUrl = profile.pictureUrl ?: pictureUrlFlowValue()
                            )
                            _networkStats.value = Pair(profile.followerCount, profile.followingCount)
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private suspend fun fullNameFlowValue() = dataStoreManager.fullNameFlow.first()
    private suspend fun mobileNumberFlowValue() = dataStoreManager.mobileNumberFlow.first()
    private suspend fun pictureUrlFlowValue() = dataStoreManager.pictureUrlFlow.first()

    fun updateProfile(fullName: String, email: String, mobileNumber: String, pictureUrl: String) {
        viewModelScope.launch {
            dataStoreManager.updateProfileInfo(
                fullName = fullName.takeIf { it.isNotBlank() },
                email = email.takeIf { it.isNotBlank() },
                mobileNumber = mobileNumber.takeIf { it.isNotBlank() },
                pictureUrl = pictureUrl.takeIf { it.isNotBlank() }
            )
        }
    }

    fun updateProfilePicture(uri: String) {
        viewModelScope.launch {
            dataStoreManager.updateProfileInfo(
                fullName = null,
                email = null,
                mobileNumber = null,
                pictureUrl = uri
            )
        }
    }

    fun requestLogoutConfirmation() {
        if (_uiState.value.isLoggingOut) return
        _uiState.update { it.copy(showLogoutConfirmation = true) }
    }

    fun dismissLogoutConfirmation() {
        if (_uiState.value.isLoggingOut) return
        _uiState.update { it.copy(showLogoutConfirmation = false) }
    }

    fun confirmLogout() {
        if (_uiState.value.isLoggingOut) return
        _uiState.update { it.copy(showLogoutConfirmation = false, isLoggingOut = true) }
        viewModelScope.launch {
            authRepository.logout()
            _uiState.update { it.copy(isLoggingOut = false) }
            _sideEffect.send(ProfileSideEffect.NavigateToLogin)
        }
    }
}
