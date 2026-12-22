package com.sunflower.pinpic.data.local.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "clusters")
data class ClusterEntity(
    @PrimaryKey(autoGenerate = true)
    val localClusterId: Int = 0,
    val globalClusterId: Long? = null,
    @Embedded
    val location: Location? = null,
    val thumbnailId: Int? = null,
    val photoCount: Int = 0,
    val visibility: Visibility = Visibility.PRIVATE,
    val publicPhotoCount: Int = 0,
    val privatePhotoCount: Int = 0,
    val isDeleted: Boolean = false,
    val revision: Long = 0L
) {
    fun calculateVisibility(): Visibility {
        return if (publicPhotoCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
    }
}
