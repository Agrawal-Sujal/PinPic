package com.sunflower.pinpic.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class UserClusterLocation(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationName: String? = null
)

@Serializable
data class UserClusterResponse(
    // Opaque key: either a numeric cluster ID ("123") or a synthetic singleton photo pin ("photo_456")
    val clusterId: String,
    val userId: Long,
    val location: UserClusterLocation? = null,
    val thumbnailPhotoId: Long? = null,
    val thumbnailUrl: String? = null,
    val photoCount: Int = 0,
    val visibility: String? = null,
    val photos: List<UserPhotoResponse> = emptyList()
)

