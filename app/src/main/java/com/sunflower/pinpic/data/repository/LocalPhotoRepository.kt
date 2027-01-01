package com.sunflower.pinpic.data.repository

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.room.withTransaction
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.AppDatabase
import com.sunflower.pinpic.data.local.dao.PhotoDao
import com.sunflower.pinpic.data.local.entity.ClusterEntity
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

private const val TAG = "LocalPhotoRepository"

fun currentUtcIsoTimestamp(): String {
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

        // Never return empty ghost clusters (clusters with 0 active non-deleted photos)
        return clusters.mapNotNull { entity ->
            val liveCount = dao.getPhotoCountForCluster(entity.localClusterId)
            if (liveCount <= 0) return@mapNotNull null

            val thumbnailEntity = entity.thumbnailId
                ?.let { photosMap[it] }
                ?.takeIf { !it.isDeleted && it.clusterId == entity.localClusterId }
                ?: dao.getFirstPhotoForCluster(entity.localClusterId)
                ?: return@mapNotNull null

            entity.copy(photoCount = liveCount).toDomain(thumbnail = thumbnailEntity.toDomain())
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

    /**
     * Atomically creates a cluster and saves+links all photos inside one transaction,
     * preventing ghost clusters and racing sync pushes.
     */
    suspend fun savePhotosWithNewCluster(
        photos: List<Photo>,
        location: Location
    ): Pair<Int, List<Int>> {
        if (photos.isEmpty()) return Pair(-1, emptyList())
        val result = database.withTransaction {
            val publicCount = photos.count { it.visibility == Visibility.PUBLIC }
            val privateCount = photos.size - publicCount
            val visibility = if (publicCount > 0) Visibility.PUBLIC else Visibility.PRIVATE

            val clusterId = dao.insertCluster(
                ClusterEntity(
                    location = location.toEntity(),
                    thumbnailId = null,
                    photoCount = photos.size,
                    visibility = visibility,
                    publicPhotoCount = publicCount,
                    privatePhotoCount = privateCount,
                    localVersion = 1L,
                    syncStatus = SyncStatus.PENDING
                )
            ).toInt()

            val insertedPhotoIds = photos.map { photo ->
                dao.insertPhoto(
                    photo.toEntity().copy(
                        clusterId = clusterId,
                        globalClusterId = null,
                        clearCluster = false,
                        localVersion = 1L,
                        syncStatus = SyncStatus.PENDING
                    )
                ).toInt()
            }

            if (insertedPhotoIds.isNotEmpty()) {
                val created = dao.getClusterById(clusterId)
                if (created != null) {
                    dao.updateCluster(created.copy(thumbnailId = insertedPhotoIds.first()))
                }
            }
            Pair(clusterId, insertedPhotoIds)
        }
        syncScheduler.scheduleSync()
        return result
    }

    /**
     * Atomically inserts new photos directly into an existing cluster and recalculates stats.
     */
    suspend fun addNewPhotosToExistingCluster(
        photos: List<Photo>,
        clusterId: Int
    ): Boolean {
        if (photos.isEmpty()) return false
        return try {
            val updated = database.withTransaction {
                val targetCluster = dao.getClusterById(clusterId) ?: return@withTransaction false
                if (targetCluster.isDeleted) return@withTransaction false

                photos.forEach { photo ->
                    dao.insertPhoto(
                        photo.toEntity().copy(
                            clusterId = clusterId,
                            globalClusterId = targetCluster.globalClusterId,
                            location = targetCluster.location,
                            clearLocation = false,
                            clearCluster = false,
                            localVersion = 1L,
                            syncStatus = SyncStatus.PENDING
                        )
                    )
                }

                cleanupOrRecalculateClustersLocked(listOf(clusterId))
                true
            }
            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (e: Exception) {
            Log.e(TAG, "addNewPhotosToExistingCluster failed", e)
            false
        }
    }

    /**
     * Returns all non-deleted local photos for picker UIs (e.g. Add from Gallery in cluster sheet).
     */
    suspend fun getAllPhotosSnapshot(): List<Photo> {
        return try {
            dao.getAllPhotos().filter { !it.isDeleted }.map { it.toDomain() }
        } catch (e: Exception) {
            Log.e(TAG, "getAllPhotosSnapshot failed", e)
            emptyList()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun updatePhoto(photo: Photo): Boolean {
        return try {
            val updated = database.withTransaction {
                val existing = dao.getPhotoById(photo.localPhotoId) ?: return@withTransaction false
                val incoming = photo.toEntity()
                val clusterChanged = incoming.clusterId != existing.clusterId
                val resolvedGlobalClusterId = if (clusterChanged) {
                    incoming.clusterId?.let { dao.getClusterById(it)?.globalClusterId }
                } else {
                    existing.globalClusterId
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
                if (clusterChanged) {
                    val affected = listOfNotNull(existing.clusterId, incoming.clusterId).distinct()
                    cleanupOrRecalculateClustersLocked(affected)
                }
                true
            }
            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (e: Exception) {
            Log.e(TAG, "updatePhoto failed for localPhotoId=${photo.localPhotoId}", e)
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
                cleanupOrRecalculateClustersLocked(affectedClusterIds)
            }

            syncScheduler.scheduleSync()
            true
        } catch (e: Exception) {
            Log.e(TAG, "updatePhotosVisibility failed", e)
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
            val updated = database.withTransaction {
                val existing = dao.getClusterById(cluster.localClusterId) ?: return@withTransaction false
                if (existing.isDeleted) return@withTransaction false
                val incoming = cluster.toEntity()
                val validThumbId = incoming.thumbnailId?.takeIf { thumbId ->
                    val thumb = dao.getPhotoById(thumbId)
                    thumb != null && !thumb.isDeleted && thumb.clusterId == existing.localClusterId
                } ?: existing.thumbnailId
                dao.updateCluster(
                    existing.copy(
                        globalClusterId = incoming.globalClusterId ?: existing.globalClusterId,
                        location = incoming.location ?: existing.location,
                        thumbnailId = validThumbId,
                        photoCount = if (incoming.photoCount > 0) incoming.photoCount else existing.photoCount,
                        publicPhotoCount = if (incoming.photoCount > 0) incoming.publicPhotoCount else existing.publicPhotoCount,
                        privatePhotoCount = if (incoming.photoCount > 0) incoming.privatePhotoCount else existing.privatePhotoCount,
                        visibility = if (incoming.photoCount > 0) incoming.visibility else existing.visibility,
                        revision = existing.revision,
                        localVersion = existing.localVersion + 1L,
                        syncStatus = SyncStatus.PENDING
                    )
                )
                true
            }
            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (e: Exception) {
            Log.e(TAG, "updateCluster failed for localClusterId=${cluster.localClusterId}", e)
            false
        }
    }

    suspend fun updateClusterThumbnail(clusterId: Int, thumbnailPhotoId: Int): Boolean {
        return try {
            val updated = database.withTransaction {
                val existing = dao.getClusterById(clusterId) ?: return@withTransaction false
                if (existing.isDeleted) return@withTransaction false
                val thumb = dao.getPhotoById(thumbnailPhotoId) ?: return@withTransaction false
                if (thumb.isDeleted || thumb.clusterId != clusterId) return@withTransaction false
                dao.updateCluster(
                    existing.copy(
                        thumbnailId = thumbnailPhotoId,
                        localVersion = existing.localVersion + 1L,
                        syncStatus = SyncStatus.PENDING
                    )
                )
                true
            }
            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (e: Exception) {
            Log.e(TAG, "updateClusterThumbnail failed for clusterId=$clusterId", e)
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun deletePhotos(photos: List<Photo>): Boolean {
        return try {
            dao.deletePhotosAndCleanupClusters(photos.map { it.toEntity() })
            syncScheduler.scheduleSync()
            true
        } catch (e: Exception) {
            Log.e(TAG, "deletePhotos failed", e)
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override suspend fun addPhotosInCluster(photos: List<Photo>, cluster: Cluster): Boolean {
        return try {
            val now = currentUtcIsoTimestamp()
            val updated = database.withTransaction {
                val clusterId = cluster.localClusterId
                val targetCluster = dao.getClusterById(clusterId) ?: return@withTransaction false
                if (targetCluster.isDeleted) return@withTransaction false
                val photoIds = photos.map { it.localPhotoId }
                val previousClusterIds = dao.getClusterIdsForPhotoIds(photoIds).distinct()
                val targetLocation = targetCluster.location

                val existingPhotos = dao.getPhotosByIds(photoIds)
                existingPhotos.forEach { existing ->
                    if (existing.isDeleted || existing.clusterId == clusterId) return@forEach
                    val oldLoc = existing.location
                    val locationChanged = (oldLoc == null) != (targetLocation == null) ||
                        (oldLoc != null && targetLocation != null && (
                            kotlin.math.abs(oldLoc.latitude - targetLocation.latitude) >= 1e-6 ||
                                kotlin.math.abs(oldLoc.longitude - targetLocation.longitude) >= 1e-6
                            ))

                    val isLocEdited = if (locationChanged) true else existing.isLocationEdited
                    val origLat = if (locationChanged && !existing.isLocationEdited) oldLoc?.latitude else existing.originalLatitude
                    val origLng = if (locationChanged && !existing.isLocationEdited) oldLoc?.longitude else existing.originalLongitude
                    val origName = if (locationChanged && !existing.isLocationEdited) oldLoc?.locationName else existing.originalLocationName

                    dao.updatePhoto(
                        existing.copy(
                            clusterId = clusterId,
                            globalClusterId = targetCluster.globalClusterId,
                            location = targetLocation?.copy(isEdited = isLocEdited) ?: oldLoc,
                            isLocationEdited = isLocEdited,
                            originalLatitude = origLat,
                            originalLongitude = origLng,
                            originalLocationName = origName,
                            clearLocation = false,
                            clearCluster = false,
                            editedAt = now,
                            localVersion = existing.localVersion + 1L,
                            syncStatus = SyncStatus.PENDING
                        )
                    )
                }

                val affectedClusterIds = (previousClusterIds + clusterId).distinct()
                cleanupOrRecalculateClustersLocked(affectedClusterIds)
                true
            }
            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (e: Exception) {
            Log.e(TAG, "addPhotosInCluster failed", e)
            false
        }
    }

    private suspend fun cleanupOrRecalculateClustersLocked(clusterIds: List<Int>) {
        for (affectedId in clusterIds.distinct()) {
            val affectedCluster = dao.getClusterById(affectedId) ?: continue
            if (affectedCluster.isDeleted) continue
            val remainingCount = dao.getPhotoCountForCluster(affectedId)
            if (remainingCount == 0) {
                if (affectedCluster.globalClusterId != null) {
                    dao.softDeleteClusters(listOf(affectedId))
                } else {
                    dao.purgeClusterById(affectedId)
                }
            } else {
                val publicCount = dao.getPhotoCountForClusterAndVisibility(affectedId, Visibility.PUBLIC)
                val privateCount = dao.getPhotoCountForClusterAndVisibility(affectedId, Visibility.PRIVATE)
                val newVisibility = if (publicCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
                val thumbValid = affectedCluster.thumbnailId?.let { thumbId ->
                    dao.getPhotoById(thumbId)?.let { !it.isDeleted && it.clusterId == affectedId }
                } ?: false
                val newThumbId = if (thumbValid) {
                    affectedCluster.thumbnailId
                } else {
                    dao.getFirstPhotoForCluster(affectedId)?.localPhotoId
                }
                dao.updateCluster(
                    affectedCluster.copy(
                        visibility = newVisibility,
                        publicPhotoCount = publicCount,
                        privatePhotoCount = privateCount,
                        photoCount = remainingCount,
                        thumbnailId = newThumbId,
                        localVersion = affectedCluster.localVersion + 1L,
                        syncStatus = SyncStatus.PENDING
                    )
                )
            }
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
            val updated = database.withTransaction {
                val existing = dao.getPhotoById(photo.localPhotoId) ?: return@withTransaction false
                if (existing.isDeleted) return@withTransaction false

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

                val oldClusterId = existing.clusterId
                val updatedClusterId: Int?
                val updatedGlobalClusterId: Long?
                val clearLocation: Boolean
                val clearCluster: Boolean

                if (finalLocation == null) {
                    // Location cleared: unlink from old cluster and clean it up
                    updatedClusterId = null
                    updatedGlobalClusterId = null
                    clearLocation = true
                    clearCluster = oldClusterId != null || existing.clearCluster
                } else if (oldClusterId == null) {
                    // Location added to an unclustered photo: create a new cluster
                    val newClusterVis = newVisibility
                    updatedClusterId = dao.insertCluster(
                        ClusterEntity(
                            location = finalLocation,
                            thumbnailId = existing.localPhotoId,
                            photoCount = 1,
                            visibility = newClusterVis,
                            publicPhotoCount = if (newClusterVis == Visibility.PUBLIC) 1 else 0,
                            privatePhotoCount = if (newClusterVis == Visibility.PRIVATE) 1 else 0,
                            localVersion = 1L,
                            syncStatus = SyncStatus.PENDING
                        )
                    ).toInt()
                    updatedGlobalClusterId = null
                    clearLocation = false
                    clearCluster = false
                } else {
                    updatedClusterId = oldClusterId
                    updatedGlobalClusterId = existing.globalClusterId
                    clearLocation = false
                    clearCluster = false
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
                    globalClusterId = updatedGlobalClusterId,
                    localVersion = existing.localVersion + 1L,
                    syncStatus = SyncStatus.PENDING
                )
                dao.updatePhoto(updatedPhoto)

                // Clean up old cluster if unlinked, and update location for single-photo cluster
                if (oldClusterId != null && oldClusterId != updatedClusterId) {
                    cleanupOrRecalculateClustersLocked(listOf(oldClusterId))
                } else if (updatedClusterId != null) {
                    val cluster = dao.getClusterById(updatedClusterId)
                    if (cluster != null && !cluster.isDeleted) {
                        val clusterPhotos = dao.getPhotosByClusterIds(listOf(updatedClusterId))
                        val publicCount = dao.getPhotoCountForClusterAndVisibility(updatedClusterId, Visibility.PUBLIC)
                        val privateCount = dao.getPhotoCountForClusterAndVisibility(updatedClusterId, Visibility.PRIVATE)
                        val newClusterVis = if (publicCount > 0) Visibility.PUBLIC else Visibility.PRIVATE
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
                true
            }

            if (updated) syncScheduler.scheduleSync()
            updated
        } catch (e: Exception) {
            Log.e(TAG, "editPhotoDetails failed for localPhotoId=${photo.localPhotoId}", e)
            false
        }
    }
}
