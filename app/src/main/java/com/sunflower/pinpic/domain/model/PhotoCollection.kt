package com.sunflower.pinpic.domain.model

import com.sunflower.pinpic.data.local.entity.CollectionType

data class PhotoCollection(
    val id: String,
    val type: CollectionType,
    val title: String,
    val description: String? = null,
    val photos: List<Photo> = emptyList(),
    val coverPhoto: Photo? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val createdAt: String = "",
    val updatedAt: String = ""
)
