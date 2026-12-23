package com.sunflower.pinpic.data.local.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "clusters",
    indices = [
        Index(value = ["globalClusterId"]),
        Index(value = ["syncStatus"])
    ]
)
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
    val revision: Long = 0L,
    val localVersion: Long = 0L,
    val syncStatus: SyncStatus = SyncStatus.SYNCED
) {
    fun calculateVisibility(): Visibility {
        return if (publicPhotoCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
    }
}
