package com.sunflower.pinpic.data.mapper

import com.sunflower.pinpic.data.local.entity.ClusterEntity
import com.sunflower.pinpic.data.local.entity.PhotoEntity
import com.sunflower.pinpic.domain.model.Cluster
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.data.local.entity.Location as EntityLocation
import com.sunflower.pinpic.domain.model.Location as DomainLocation

fun DomainLocation.toEntity(): EntityLocation {
    return EntityLocation(
        latitude = latitude,
        longitude = longitude,
        locationName = locationName,
        isEdited = isEdited
    )
}

fun EntityLocation.toDomain(): DomainLocation {
    return DomainLocation(
        latitude = latitude,
        longitude = longitude,
        locationName = locationName,
        isEdited = isEdited
    )
}

fun Photo.toEntity(): PhotoEntity {
    return PhotoEntity(
        localPhotoId = localPhotoId,
        globalPhotoId = globalPhotoId,
        clusterId = clusterId,
        userId = userId,
        photoName = photoName,
        photoUrl = remotePhotoUrl,
        takenAt = takenAt,
        uploadedAt = uploadedAt,
        editedAt = editedAt,
        location = location?.toEntity(),
        isLocationEdited = isLocationEdited,
        isDateEdited = isDateEdited,
        originalLatitude = originalLatitude,
        originalLongitude = originalLongitude,
        originalLocationName = originalLocationName,
        originalTakenAt = originalTakenAt,
        visibility = visibility,
        photoUri = photoUrl, // assuming photoUrl in domain maps to photoUri in entity
        previewPhotoUri = previewPhotoUrl,
        lowerResolutionPhotoUri = lowerResolutionPhotoUrl,
        previewPhotoUrl = remotePreviewPhotoUrl,
        thumbnailPhotoUrl = remoteThumbnailPhotoUrl
    )
}

fun PhotoEntity.toDomain(): Photo {
    return Photo(
        localPhotoId = localPhotoId,
        globalPhotoId = globalPhotoId,
        clusterId = clusterId,
        userId = userId,
        photoName = photoName,
        takenAt = takenAt,
        uploadedAt = uploadedAt,
        editedAt = editedAt,
        location = location?.toDomain(),
        isLocationEdited = isLocationEdited,
        isDateEdited = isDateEdited,
        originalLatitude = originalLatitude,
        originalLongitude = originalLongitude,
        originalLocationName = originalLocationName,
        originalTakenAt = originalTakenAt,
        visibility = visibility,
        photoUrl = photoUri,
        previewPhotoUrl = previewPhotoUri,
        lowerResolutionPhotoUrl = lowerResolutionPhotoUri,
        remotePhotoUrl = photoUrl,
        remotePreviewPhotoUrl = previewPhotoUrl,
        remoteThumbnailPhotoUrl = thumbnailPhotoUrl
    )
}

fun Cluster.toEntity(): ClusterEntity {
    return ClusterEntity(
        localClusterId = localClusterId,
        globalClusterId = globalClusterId,
        location = location?.toEntity(),
        thumbnailId = thumbnail?.localPhotoId?.takeIf { it > 0 },
        photoCount = photoCount,
        visibility = visibility,
        publicPhotoCount = publicPhotoCount,
        privatePhotoCount = privatePhotoCount
    )
}

fun ClusterEntity.toDomain(photos: List<Photo>? = null, thumbnail: Photo? = null): Cluster {
    return Cluster(
        localClusterId = localClusterId,
        globalClusterId = globalClusterId,
        photos = photos,
        location = location?.toDomain(),
        thumbnail = thumbnail,
        photoCount = photoCount,
        visibility = visibility,
        publicPhotoCount = publicPhotoCount,
        privatePhotoCount = privatePhotoCount
    )
}
