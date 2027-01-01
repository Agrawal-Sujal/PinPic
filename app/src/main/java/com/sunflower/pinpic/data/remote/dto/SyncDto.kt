package com.sunflower.pinpic.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class LocationSyncDto(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationName: String? = null
)

@Serializable
data class ClusterSyncDto(
    val localId: String? = null,
    val globalClusterId: Long? = null,
    val location: LocationSyncDto? = null,
    val thumbnailPhotoGlobalId: Long? = null,
    val thumbnailPhotoLocalId: String? = null,
    val photoCount: Int? = null,
    val visibility: String? = null,
    val publicPhotoCount: Int? = null,
    val privatePhotoCount: Int? = null,
    val isDeleted: Boolean? = false,
    val revision: Long? = null
)

@Serializable
data class PhotoSyncDto(
    val localId: String? = null,
    val globalPhotoId: Long? = null,
    val globalClusterId: Long? = null,
    val name: String? = null,
    val photoUrl: String? = null,
    val previewUrl: String? = null,
    val thumbnailUrl: String? = null,
    val takenAt: String? = null,
    val editedAt: String? = null,
    val location: LocationSyncDto? = null,
    val isLocationEdited: Boolean? = null,
    val isDateEdited: Boolean? = null,
    val originalLatitude: Double? = null,
    val originalLongitude: Double? = null,
    val originalLocationName: String? = null,
    val originalTakenAt: String? = null,
    val clearLocation: Boolean? = null,
    val clearCluster: Boolean? = null,
    val visibility: String? = null,
    val size: Long? = null,
    val previewSize: Long? = null,
    val thumbnailSize: Long? = null,
    val isDeleted: Boolean? = false,
    val revision: Long? = null
)

@Serializable
data class PhotoDeltaDto(
    val photoId: Long,
    val revision: Long = 0L,
    val isEcho: Boolean = false,
    val isDeleted: Boolean = false,
    val clusterId: Long? = null,
    val name: String? = null,
    val photoUrl: String? = null,
    val previewUrl: String? = null,
    val thumbnailUrl: String? = null,
    val takenAt: String? = null,
    val editedAt: String? = null,
    val location: LocationSyncDto? = null,
    val isLocationEdited: Boolean? = null,
    val isDateEdited: Boolean? = null,
    val originalLatitude: Double? = null,
    val originalLongitude: Double? = null,
    val originalLocationName: String? = null,
    val originalTakenAt: String? = null,
    val visibility: String? = null,
    val size: Long? = null,
    val previewSize: Long? = null,
    val thumbnailSize: Long? = null,
    val clusterCleared: Boolean? = null,
    val locationCleared: Boolean? = null,
    val originalLocationCleared: Boolean? = null,
    val originalTakenAtCleared: Boolean? = null
)

@Serializable
data class ClusterDeltaDto(
    val clusterId: Long,
    val revision: Long = 0L,
    val isEcho: Boolean = false,
    val isDeleted: Boolean = false,
    val location: LocationSyncDto? = null,
    val thumbnailPhotoId: Long? = null,
    val photoCount: Int? = null,
    val visibility: String? = null,
    val publicPhotoCount: Int? = null,
    val privatePhotoCount: Int? = null,
    val thumbnailCleared: Boolean? = null
)

@Serializable
data class SyncIdMappingDto(
    val localId: String? = null,
    val globalId: Long? = null,
    val revision: Long? = null
)

@Serializable
data class SyncRejectionDto(
    val localId: String? = null,
    val globalId: Long? = null,
    val reason: String? = null
)

@Serializable
data class SyncPushRequest(
    val deviceId: String,
    val clusters: List<ClusterSyncDto>? = null,
    val photos: List<PhotoSyncDto>? = null
)

@Serializable
data class SyncPushResponse(
    val status: String,
    val message: String? = null,
    val clusterIdMappings: List<SyncIdMappingDto> = emptyList(),
    val photoIdMappings: List<SyncIdMappingDto> = emptyList(),
    val rejectedClusters: List<SyncRejectionDto>? = null,
    val rejectedPhotos: List<SyncRejectionDto>? = null
)

@Serializable
data class DeltaSyncPullResponse(
    val clusters: List<ClusterDeltaDto> = emptyList(),
    val photos: List<PhotoDeltaDto> = emptyList(),
    val nextCursor: Long = 0L,
    val hasMore: Boolean = false,
    val resetRequired: Boolean = false
)

