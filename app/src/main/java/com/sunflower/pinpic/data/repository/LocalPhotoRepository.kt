package com.sunflower.pinpic.data.repository

import android.os.Build
import androidx.annotation.RequiresApi
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.dao.PhotoDao
import com.sunflower.pinpic.data.local.dao.SyncOperationDao
import com.sunflower.pinpic.data.local.entity.EntityType
import com.sunflower.pinpic.data.local.entity.Operations
import com.sunflower.pinpic.data.local.entity.Status
import com.sunflower.pinpic.data.local.entity.SyncOperationEntity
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
import java.time.Instant
import javax.inject.Inject

class LocalPhotoRepository @Inject constructor(
    private val dao: PhotoDao,
    private val syncOperationDao: SyncOperationDao,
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
        val id = dao.insertPhoto(photo.toEntity()).toInt()
        val now = Instant.now().toString()
        syncOperationDao.insertOperation(
            SyncOperationEntity(
                entityType = EntityType.PHOTOS,
                entityId = id.toString(),
                operation = Operations.ADD,
                status = Status.PENDING,
                createdAt = now
            )
        )
        syncScheduler.scheduleSync()
        return id
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun savePhotos(photos: List<Photo>): List<Int> {
        val ids = photos.map { dao.insertPhoto(it.toEntity()).toInt() }
        val now = Instant.now().toString()
        val operations = ids.map { id ->
            SyncOperationEntity(
                entityType = EntityType.PHOTOS,
                entityId = id.toString(),
                operation = Operations.ADD,
                status = Status.PENDING,
                createdAt = now
            )
        }
        syncOperationDao.insertOperations(operations)
        syncScheduler.scheduleSync()
        return ids
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updatePhoto(photo: Photo): Boolean {
        return try {
            dao.updatePhoto(photo.toEntity())
            val now = Instant.now().toString()
            syncOperationDao.insertOperation(
                SyncOperationEntity(
                    entityType = EntityType.PHOTOS,
                    entityId = photo.localPhotoId.toString(),
                    operation = Operations.UPDATE,
                    status = Status.PENDING,
                    createdAt = now
                )
            )
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updatePhotosVisibility(photos: List<Photo>, visibility: Visibility): Boolean {
        if (photos.isEmpty()) return true
        return try {
            val now = Instant.now().toString()
            val photoIds = photos.map { it.localPhotoId }
            dao.updatePhotosVisibility(photoIds, visibility, now)

            val affectedClusterIds = dao.getClusterIdsForPhotoIds(photoIds).distinct()
            val clusterOperations = mutableListOf<SyncOperationEntity>()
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
                        photoCount = publicCount + privateCount
                    )
                )
                clusterOperations.add(
                    SyncOperationEntity(
                        entityType = EntityType.CLUSTER,
                        entityId = clusterId.toString(),
                        operation = Operations.UPDATE,
                        status = Status.PENDING,
                        createdAt = now
                    )
                )
            }

            val operations = photoIds.map { id ->
                SyncOperationEntity(
                    entityType = EntityType.PHOTOS,
                    entityId = id.toString(),
                    operation = Operations.UPDATE,
                    status = Status.PENDING,
                    createdAt = now
                )
            } + clusterOperations
            syncOperationDao.insertOperations(operations)
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun saveCluster(cluster: Cluster): Int {
        val id = dao.insertCluster(cluster.toEntity()).toInt()
        val now = Instant.now().toString()
        syncOperationDao.insertOperation(
            SyncOperationEntity(
                entityType = EntityType.CLUSTER,
                entityId = id.toString(),
                operation = Operations.ADD,
                status = Status.PENDING,
                createdAt = now
            )
        )
        syncScheduler.scheduleSync()
        return id
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updateCluster(cluster: Cluster): Boolean {
        return try {
            dao.updateCluster(cluster.toEntity())
            val now = Instant.now().toString()
            syncOperationDao.insertOperation(
                SyncOperationEntity(
                    entityType = EntityType.CLUSTER,
                    entityId = cluster.localClusterId.toString(),
                    operation = Operations.UPDATE,
                    status = Status.PENDING,
                    createdAt = now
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
            val now = Instant.now().toString()
            val cleanupResult = dao.deletePhotosAndCleanupClusters(photos.map { it.toEntity() })

            val photoOperations = photos.map { photo ->
                SyncOperationEntity(
                    entityType = EntityType.PHOTOS,
                    entityId = photo.localPhotoId.toString(),
                    operation = Operations.DELETE,
                    status = Status.PENDING,
                    createdAt = now
                )
            }

            val clusterDeleteOperations = cleanupResult.softDeletedClusterIds.map { clusterId ->
                SyncOperationEntity(
                    entityType = EntityType.CLUSTER,
                    entityId = clusterId.toString(),
                    operation = Operations.DELETE,
                    status = Status.PENDING,
                    createdAt = now
                )
            }

            val clusterUpdateOperations = cleanupResult.updatedClusterIds.map { clusterId ->
                SyncOperationEntity(
                    entityType = EntityType.CLUSTER,
                    entityId = clusterId.toString(),
                    operation = Operations.UPDATE,
                    status = Status.PENDING,
                    createdAt = now
                )
            }

            syncOperationDao.insertOperations(photoOperations + clusterDeleteOperations + clusterUpdateOperations)
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun addPhotosInCluster(photos: List<Photo>, cluster: Cluster): Boolean {
        return try {
            val clusterId = cluster.localClusterId
            val photoIds = photos.map { it.localPhotoId }
            dao.updateClusterIdForPhotos(photoIds, clusterId)
            val now = Instant.now().toString()
            val operations = photoIds.map { id ->
                SyncOperationEntity(
                    entityType = EntityType.PHOTOS,
                    entityId = id.toString(),
                    operation = Operations.UPDATE,
                    status = Status.PENDING,
                    createdAt = now
                )
            }
            syncOperationDao.insertOperations(operations)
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
            val now = Instant.now().toString()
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
                clusterId = updatedClusterId
            )

            dao.updatePhoto(updatedPhoto)

            val ops = mutableListOf(
                SyncOperationEntity(
                    entityType = EntityType.PHOTOS,
                    entityId = existing.localPhotoId.toString(),
                    operation = Operations.UPDATE,
                    status = Status.PENDING,
                    createdAt = now
                )
            )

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
                            photoCount = publicCount + privateCount
                        )
                    )
                    ops.add(
                        SyncOperationEntity(
                            entityType = EntityType.CLUSTER,
                            entityId = updatedClusterId.toString(),
                            operation = Operations.UPDATE,
                            status = Status.PENDING,
                            createdAt = now
                        )
                    )
                }
            }

            syncOperationDao.insertOperations(ops)
            syncScheduler.scheduleSync()
            true
        } catch (_: Exception) {
            false
        }
    }
}
