package com.sunflower.pinpic.data.repository

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.room.withTransaction
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.AppDatabase
import com.sunflower.pinpic.data.local.dao.PhotoDao
import com.sunflower.pinpic.data.local.entity.SyncStatus
import com.sunflower.pinpic.data.local.entity.Visibility
import com.sunflower.pinpic.data.mapper.toDomain
import com.sunflower.pinpic.data.mapper.toEntity
import com.sunflower.pinpic.domain.model.Cluster
import com.sunflower.pinpic.domain.model.Location
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.domain.repository.PhotoRepository
import com.sunflower.pinpic.worker.SyncScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject

private fun currentUtcIsoTimestamp(): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
    formatter.timeZone = TimeZone.getTimeZone("UTC")
    return formatter.format(Date())
}

class LocalPhotoRepository @Inject constructor(
    private val database: AppDatabase,
    private val dao: PhotoDao,
    private val syncScheduler: SyncScheduler
) : PhotoRepository {

    override fun getAllPhotosFlow(): Flow<Result<List<Photo>>> {
        return dao.getAllPhotosFlow().map { entities ->
            try {
                Result.Success(entities.map { it.toDomain() })
            } catch (e: Exception) {
                Result.Error(e.message ?: "An error occurred")
            }
        }
    }

    override suspend fun getUnMergedCluster(): List<Cluster> {
        val clusters = dao.getAllClusters()
        if (clusters.isEmpty()) return emptyList()

        val thumbnailIds = clusters.mapNotNull { it.thumbnailId }.distinct()
        val photosMap = if (thumbnailIds.isNotEmpty()) {
            dao.getPhotosByIds(thumbnailIds).associateBy { it.localPhotoId }
        } else {
            emptyMap()
        }

        return clusters.map { entity ->
            val thumbnailEntity = entity.thumbnailId?.let { photosMap[it] }
                ?: dao.getFirstPhotoForCluster(entity.localClusterId)
            entity.toDomain(thumbnail = thumbnailEntity?.toDomain())
        }
    }

    override suspend fun getPhotosOfCluster(clusterId: Int): List<Photo> {
        val photos = dao.getPhotosByClusterIds(listOf(clusterId))
        return photos.map { it.toDomain() }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun savePhoto(photo: Photo): Int {
        val globalClusterId = photo.clusterId?.let { dao.getClusterById(it)?.globalClusterId }
        val id = dao.insertPhoto(
            photo.toEntity().copy(
                globalClusterId = globalClusterId,
                localVersion = 1L,
                syncStatus = SyncStatus.PENDING
            )
        ).toInt()
        syncScheduler.scheduleSync()
        return id
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun savePhotos(photos: List<Photo>): List<Int> {
        val ids = database.withTransaction {
            val clusterGlobalIds = photos.mapNotNull { it.clusterId }.distinct()
                .associateWith { dao.getClusterById(it)?.globalClusterId }
            photos.map { photo ->
                dao.insertPhoto(
                    photo.toEntity().copy(
                        globalClusterId = photo.clusterId?.let { clusterGlobalIds[it] },
                        localVersion = 1L,
                        syncStatus = SyncStatus.PENDING
                    )
                ).toInt()
            }
        }
        syncScheduler.scheduleSync()
        return ids
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updatePhoto(photo: Photo): Boolean {
        return try {
            val updated = database.withTransaction {
                val existing = dao.getPhotoById(photo.localPhotoId) ?: return@withTransaction false
                val incoming = photo.toEntity()
                val resolvedGlobalClusterId = incoming.clusterId?.let {
                    dao.getClusterById(it)?.globalClusterId
                }
                val clearCluster = if (incoming.clusterId == null && existing.clusterId != null) {
                    true
                } else if (incoming.clusterId != null) {
                    false
                } else {
                    existing.clearCluster
                }
                val clearLocation = if (incoming.location == null && existing.location != null) {
                    true
                } else if (incoming.location != null) {
                    false
                } else {
                    existing.clearLocation
                }
                dao.updatePhoto(
                    incoming.copy(
                        globalPhotoId = incoming.globalPhotoId ?: existing.globalPhotoId,
                        globalClusterId = resolvedGlobalClusterId,
                        photoUrl = incoming.photoUrl ?: existing.photoUrl,
                        previewPhotoUrl = incoming.previewPhotoUrl ?: existing.previewPhotoUrl,
                        thumbnailPhotoUrl = incoming.thumbnailPhotoUrl ?: existing.thumbnailPhotoUrl,
                        clearLocation = clearLocation,
                        clearCluster = clearCluster,
                        revision = existing.revision,
                        localVersion = existing.localVersion + 1L,
                        syncStatus = SyncStatus.PENDING
                    )
                )
                true
            }
            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updatePhotosVisibility(photos: List<Photo>, visibility: Visibility): Boolean {
        if (photos.isEmpty()) return true
        return try {
            database.withTransaction {
                val now = currentUtcIsoTimestamp()
                val photoIds = photos.map { it.localPhotoId }
                dao.updatePhotosVisibility(photoIds, visibility, now)

                val affectedClusterIds = dao.getClusterIdsForPhotoIds(photoIds).distinct()
                for (clusterId in affectedClusterIds) {
                    val cluster = dao.getClusterById(clusterId) ?: continue
                    val publicCount =
                        dao.getPhotoCountForClusterAndVisibility(clusterId, Visibility.PUBLIC)
                    val privateCount =
                        dao.getPhotoCountForClusterAndVisibility(clusterId, Visibility.PRIVATE)
                    val newVisibility = if (publicCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
                    dao.updateCluster(
                        cluster.copy(
                            visibility = newVisibility,
                            publicPhotoCount = publicCount,
                            privatePhotoCount = privateCount,
                            photoCount = publicCount + privateCount,
                            localVersion = cluster.localVersion + 1L,
                            syncStatus = SyncStatus.PENDING
                        )
                    )
                }
            }

            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun saveCluster(cluster: Cluster): Int {
        val id = dao.insertCluster(
            cluster.toEntity().copy(
                localVersion = 1L,
                syncStatus = SyncStatus.PENDING
            )
        ).toInt()
        syncScheduler.scheduleSync()
        return id
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updateCluster(cluster: Cluster): Boolean {
        return try {
            val existing = dao.getClusterById(cluster.localClusterId) ?: return false
            val incoming = cluster.toEntity()
            dao.updateCluster(
                incoming.copy(
                    globalClusterId = incoming.globalClusterId ?: existing.globalClusterId,
                    revision = existing.revision,
                    localVersion = existing.localVersion + 1L,
                    syncStatus = SyncStatus.PENDING
                )
            )
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun deletePhotos(photos: List<Photo>): Boolean {
        return try {
            dao.deletePhotosAndCleanupClusters(photos.map { it.toEntity() })
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun addPhotosInCluster(photos: List<Photo>, cluster: Cluster): Boolean {
        return try {
            database.withTransaction {
                val clusterId = cluster.localClusterId
                val targetCluster = dao.getClusterById(clusterId)
                val photoIds = photos.map { it.localPhotoId }
                val previousClusterIds = dao.getClusterIdsForPhotoIds(photoIds).distinct()
                dao.updateClusterIdForPhotos(photoIds, clusterId, targetCluster?.globalClusterId)

                val affectedClusterIds = (previousClusterIds + clusterId).distinct()
                for (affectedId in affectedClusterIds) {
                    val affectedCluster = dao.getClusterById(affectedId) ?: continue
                    val publicCount =
                        dao.getPhotoCountForClusterAndVisibility(affectedId, Visibility.PUBLIC)
                    val privateCount =
                        dao.getPhotoCountForClusterAndVisibility(affectedId, Visibility.PRIVATE)
                    val newVisibility = if (publicCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
                    dao.updateCluster(
                        affectedCluster.copy(
                            visibility = newVisibility,
                            publicPhotoCount = publicCount,
                            privatePhotoCount = privateCount,
                            photoCount = publicCount + privateCount,
                            localVersion = affectedCluster.localVersion + 1L,
                            syncStatus = SyncStatus.PENDING
                        )
                    )
                }
            }
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun editPhotoDetails(
        photo: Photo,
        newName: String,
        newVisibility: Visibility,
        newLocation: Location?,
        newTakenAt: String,
        resetLocation: Boolean,
        resetDate: Boolean
    ): Boolean {
        return try {
            val now = currentUtcIsoTimestamp()
            val existing = dao.getPhotoById(photo.localPhotoId) ?: return false

            // Track location edit / reset
            val finalLocation: com.sunflower.pinpic.data.local.entity.Location?
            val isLocationEdited: Boolean
            val origLat: Double?
            val origLng: Double?
            val origLocName: String?

            if (resetLocation) {
                isLocationEdited = false
                if (existing.originalLatitude != null && existing.originalLongitude != null) {
                    finalLocation = com.sunflower.pinpic.data.local.entity.Location(
                        latitude = existing.originalLatitude,
                        longitude = existing.originalLongitude,
                        locationName = existing.originalLocationName ?: "Unknown Location",
                        isEdited = false
                    )
                } else {
                    finalLocation = null
                }
                origLat = null
                origLng = null
                origLocName = null
            } else {
                val locChanged = newLocation?.latitude != existing.location?.latitude ||
                    newLocation?.longitude != existing.location?.longitude ||
                    newLocation?.locationName != existing.location?.locationName
                if (locChanged) {
                    isLocationEdited = true
                    origLat = if (existing.isLocationEdited) existing.originalLatitude else existing.location?.latitude
                    origLng = if (existing.isLocationEdited) existing.originalLongitude else existing.location?.longitude
                    origLocName = if (existing.isLocationEdited) existing.originalLocationName else existing.location?.locationName
                    finalLocation = newLocation?.toEntity()?.copy(isEdited = true)
                } else {
                    isLocationEdited = existing.isLocationEdited
                    origLat = existing.originalLatitude
                    origLng = existing.originalLongitude
                    origLocName = existing.originalLocationName
                    finalLocation = existing.location
                }
            }

            // Track date edit / reset
            val finalTakenAt: String
            val isDateEdited: Boolean
            val origTakenAt: String?

            if (resetDate) {
                isDateEdited = false
                finalTakenAt = existing.originalTakenAt ?: existing.takenAt
                origTakenAt = null
            } else {
                val dateChanged = newTakenAt != existing.takenAt
                if (dateChanged) {
                    isDateEdited = true
                    origTakenAt = if (existing.isDateEdited) existing.originalTakenAt else existing.takenAt
                    finalTakenAt = newTakenAt
                } else {
                    isDateEdited = existing.isDateEdited
                    origTakenAt = existing.originalTakenAt
                    finalTakenAt = existing.takenAt
                }
            }

            val updatedClusterId = existing.clusterId
            val clearLocation = if (finalLocation == null && (isLocationEdited || resetLocation)) {
                true
            } else if (finalLocation != null) {
                false
            } else {
                existing.clearLocation
            }
            val clearCluster = if (updatedClusterId == null && existing.clusterId != null) {
                true
            } else if (updatedClusterId != null) {
                false
            } else {
                existing.clearCluster
            }

            val updatedPhoto = existing.copy(
                photoName = newName.trim().ifBlank { existing.photoName },
                visibility = newVisibility,
                location = finalLocation,
                takenAt = finalTakenAt,
                editedAt = now,
                isLocationEdited = isLocationEdited,
                isDateEdited = isDateEdited,
                originalLatitude = origLat,
                originalLongitude = origLng,
                originalLocationName = origLocName,
                originalTakenAt = origTakenAt,
                clearLocation = clearLocation,
                clearCluster = clearCluster,
                clusterId = updatedClusterId,
                localVersion = existing.localVersion + 1L,
                syncStatus = SyncStatus.PENDING
            )

            database.withTransaction {
                dao.updatePhoto(updatedPhoto)

                // Refresh cluster counts / visibility and location if attached to a cluster
                if (updatedClusterId != null) {
                    val cluster = dao.getClusterById(updatedClusterId)
                    if (cluster != null) {
                        val publicCount = dao.getPhotoCountForClusterAndVisibility(updatedClusterId, Visibility.PUBLIC)
                        val privateCount = dao.getPhotoCountForClusterAndVisibility(updatedClusterId, Visibility.PRIVATE)
                        val newClusterVis = if (publicCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
                        val clusterPhotos = dao.getPhotosByClusterIds(listOf(updatedClusterId))
                        val newClusterLocation = if (clusterPhotos.size == 1 && finalLocation != null) {
                            finalLocation
                        } else {
                            cluster.location
                        }
                        dao.updateCluster(
                            cluster.copy(
                                location = newClusterLocation,
                                visibility = newClusterVis,
                                publicPhotoCount = publicCount,
                                privatePhotoCount = privateCount,
                                photoCount = publicCount + privateCount,
                                localVersion = cluster.localVersion + 1L,
                                syncStatus = SyncStatus.PENDING
                            )
                        )
                    }
                }
            }

            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }
}
