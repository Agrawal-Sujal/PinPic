package com.sunflower.pinpic.presentation.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.data.remote.dto.UserPhotoResponse
import com.sunflower.pinpic.data.remote.dto.UserProfileResponse
import com.sunflower.pinpic.domain.repository.UserRepository
import com.sunflower.pinpic.presentation.navigation.Screen
import com.sunflower.pinpic.presentation.profile.components.FollowListType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OtherUserProfileUiState(
    val userId: String = "",
    val currentUserId: String = "",
    val name: String = "",
    val username: String = "",
    val pictureUrl: String = "",
    val followerCount: Int = 0,
    val followingCount: Int = 0,
    val isFollowing: Boolean = false,
    val isLoading: Boolean = false,
    val isFollowActionInProgress: Boolean = false,
    val photos: List<UserPhotoResponse> = emptyList(),
    val isPhotosLoading: Boolean = false,
    val errorMessage: String? = null,
    val followListType: FollowListType? = null,
    val followListUsers: List<UserProfileResponse> = emptyList(),
    val isFollowListLoading: Boolean = false,
    val followListError: String? = null
)

@HiltViewModel
class OtherUserProfileViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val dataStoreManager: DataStoreManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(OtherUserProfileUiState())
    val uiState: StateFlow<OtherUserProfileUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val myId = dataStoreManager.userIdFlow.first() ?: ""
            _uiState.update { it.copy(currentUserId = myId) }
        }
    }

    fun initProfile(profile: Screen.OtherUserProfile) {
        if (_uiState.value.userId != profile.userId) {
            _uiState.update {
                it.copy(
                    userId = profile.userId,
                    name = profile.name ?: profile.username,
                    username = profile.username,
                    pictureUrl = profile.pictureUrl ?: "",
                    followerCount = profile.followerCount,
                    followingCount = profile.followingCount,
                    isFollowing = profile.isFollowing,
                    photos = emptyList()
                )
            }
            refreshProfile(profile.userId)
            loadPhotos(profile.userId)
        }
    }

    fun refreshProfile(userId: String) {
        viewModelScope.launch {
            when (val result = userRepository.getUserProfile(userId)) {
                is Result.Success -> {
                    val user = result.data
                    _uiState.update {
                        it.copy(
                            userId = user.id.toString(),
                            name = user.name?.takeIf { it.isNotBlank() } ?: user.username ?: "",
                            username = user.username ?: "",
                            pictureUrl = user.pictureUrl ?: "",
                            followerCount = user.followerCount,
                            followingCount = user.followingCount,
                            isFollowing = user.isFollowing
                        )
                    }
                }
                is Result.Error -> {
                    // Keep existing values
                }
            }
        }
    }

    fun loadPhotos(userId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isPhotosLoading = true) }
            when (val result = userRepository.getUserPhotos(userId)) {
                is Result.Success -> {
                    _uiState.update {
                        it.copy(
                            photos = result.data,
                            isPhotosLoading = false
                        )
                    }
                }
                is Result.Error -> {
                    _uiState.update { it.copy(isPhotosLoading = false) }
                }
            }
        }
    }

    fun toggleFollow() {
        val currentState = _uiState.value
        if (currentState.userId.isEmpty() || currentState.isFollowActionInProgress) return

        val currentlyFollowing = currentState.isFollowing
        val previousFollowerCount = currentState.followerCount
        val newFollowing = !currentlyFollowing
        val newFollowerCount = if (newFollowing) previousFollowerCount + 1 else maxOf(0, previousFollowerCount - 1)

        // Optimistic update
        _uiState.update {
            it.copy(
                isFollowing = newFollowing,
                followerCount = newFollowerCount,
                isFollowActionInProgress = true
            )
        }

        viewModelScope.launch {
            val result = if (currentlyFollowing) {
                userRepository.unfollowUser(currentState.userId)
            } else {
                userRepository.followUser(currentState.userId)
            }

            when (result) {
                is Result.Success -> {
                    _uiState.update { it.copy(isFollowActionInProgress = false) }
                    // Reload photos as friendship status affects visible photos (FRIENDS vs PUBLIC)
                    loadPhotos(currentState.userId)
                }
                is Result.Error -> {
                    // Revert optimistic update
                    _uiState.update {
                        it.copy(
                            isFollowing = currentlyFollowedState(currentlyFollowing),
                            followerCount = previousFollowerCount,
                            isFollowActionInProgress = false,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    private fun currentlyFollowedState(following: Boolean) = following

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
                }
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
                        }
                    )
                }
            }
        }
    }
}
