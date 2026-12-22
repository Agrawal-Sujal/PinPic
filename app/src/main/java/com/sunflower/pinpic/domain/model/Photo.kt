package com.sunflower.pinpic.domain.model

import com.sunflower.pinpic.data.local.entity.Visibility

data class Photo(
    val localPhotoId: Int = 0,
    val globalPhotoId: Long? = null,
    val clusterId: Int? = null,
    val userId: String,
    val photoName: String,
    val takenAt: String,
    val uploadedAt: String? = null,
    val editedAt: String,
    val location: Location? = null,
    val isLocationEdited: Boolean = false,
    val isDateEdited: Boolean = false,
    val originalLatitude: Double? = null,
    val originalLongitude: Double? = null,
    val originalLocationName: String? = null,
    val originalTakenAt: String? = null,
    val visibility: Visibility = Visibility.PRIVATE,
    val photoUrl: String,
    val lowerResolutionPhotoUrl: String? = null,
    val remotePhotoUrl: String? = null
)
