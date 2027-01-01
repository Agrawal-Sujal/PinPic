package com.sunflower.pinpic.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class UserPhotoResponse(
    val photoId: Long,
    val userId: Long,
    val clusterId: Long? = null,
    val location: UserClusterLocation? = null,
    val name: String? = null,
    val photoUrl: String? = null,
    val previewUrl: String? = null,
    val thumbnailUrl: String? = null,
    val visibility: String? = null,
    val takenAt: String? = null,
    val isLocationEdited: Boolean? = null,
    val isDateEdited: Boolean? = null,
    val originalLatitude: Double? = null,
    val originalLongitude: Double? = null,
    val originalLocationName: String? = null,
    val originalTakenAt: String? = null
)

@Serializable
data class UserPhotoPageResponse(
    val content: List<UserPhotoResponse> = emptyList(),
    val page: Int = 0,
    val size: Int = 24,
    val totalElements: Long = 0,
    val totalPages: Int = 0,
    val hasNext: Boolean = false
)

