package com.sunflower.pinpic.data.local.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "photos",
    indices = [Index(value = ["clusterId"])]
)
data class PhotoEntity(
    @PrimaryKey(autoGenerate = true)
    val localPhotoId: Int = 0,
    val globalPhotoId: Long? = null,
    val clusterId: Int? = null,
    val userId: String,
    val photoName: String,
    val photoUrl: String? = null,
    val takenAt: String,
    val uploadedAt: String? = null,
    val editedAt: String,
    @Embedded
    val location: Location? = null,
    val isLocationEdited: Boolean = false,
    val isDateEdited: Boolean = false,
    val originalLatitude: Double? = null,
    val originalLongitude: Double? = null,
    val originalLocationName: String? = null,
    val originalTakenAt: String? = null,
    val visibility: Visibility = Visibility.PRIVATE,
    val photoUri: String,
    val previewPhotoUri: String? = null,
    val lowerResolutionPhotoUri: String? = null,
    val previewPhotoUrl: String? = null,
    val thumbnailPhotoUrl: String? = null,
    val isDeleted: Boolean = false,
    val revision: Long = 0L
)
