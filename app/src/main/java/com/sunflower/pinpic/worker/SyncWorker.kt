package com.sunflower.pinpic.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.sunflower.pinpic.data.local.AppDatabase
import com.sunflower.pinpic.data.local.dao.PhotoDao
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.data.local.entity.ClusterEntity
import com.sunflower.pinpic.data.local.entity.Location
import com.sunflower.pinpic.data.local.entity.PhotoEntity
import com.sunflower.pinpic.data.local.entity.SyncStatus
import com.sunflower.pinpic.data.local.entity.Visibility
import com.sunflower.pinpic.data.remote.ImageDownloader
import com.sunflower.pinpic.data.remote.ImageUploader
import com.sunflower.pinpic.data.remote.api.PhotoApi
import com.sunflower.pinpic.data.remote.api.SyncApi
import com.sunflower.pinpic.data.remote.dto.ClusterSyncDto
import com.sunflower.pinpic.data.remote.dto.InitiateUploadRequest
import com.sunflower.pinpic.data.remote.dto.LocationSyncDto
import com.sunflower.pinpic.data.remote.dto.PhotoDeltaDto
import com.sunflower.pinpic.data.remote.dto.PhotoSyncDto
import com.sunflower.pinpic.data.remote.dto.SyncIdMappingDto
import com.sunflower.pinpic.data.remote.dto.SyncPushRequest
import com.sunflower.pinpic.domain.map.MapClusteringSystem
import com.sunflower.pinpic.domain.repository.DeviceRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val appDatabase: AppDatabase,
    private val photoDao: PhotoDao,
    private val syncApi: SyncApi,
    private val photoApi: PhotoApi,
    private val imageUploader: ImageUploader,
    private val imageDownloader: ImageDownloader,
    private val dataStoreManager: DataStoreManager,
    private val deviceRepository: DeviceRepository,
    private val mapClusteringSystem: MapClusteringSystem
) : CoroutineWorker(appContext, workerParams) {

    private data class PushOutcome(
        val shouldRetry: Boolean,
        val hadSkippedPhotos: Boolean = false,
        val hadThumbnailFollowUpFailure: Boolean = false,
        val isFatalClientError: Boolean = false
    )

    private data class DownloadedPhotoPaths(
        val photoPath: String,
        val previewPath: String?,
        val thumbnailPath: String?,
        val photoDownloaded: Boolean
    )

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val channelId = "pinpic_sync_channel"
        val notificationManager =
            applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "PinPic Sync",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background photo synchronization"
            }
            notificationManager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setContentTitle("PinPic Sync")
            .setContentText("Syncing changes with cloud...")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result {
        Log.i(TAG, "Starting background sync cycle...")
        return try {
            val token = dataStoreManager.jwtTokenFlow.first()
            if (token.isNullOrBlank()) {
                Log.w(TAG, "Sync deferred: No auth token found in DataStore.")
                return Result.success()
            }
            val authHeader = "Bearer $token"
            val userId = dataStoreManager.userIdFlow.first()
            val storedDeviceId = dataStoreManager.deviceIdFlow.first()
            val deviceId = if (!storedDeviceId.isNullOrBlank()) {
                storedDeviceId.trim()
            } else {
                deviceRepository.getOrRegisterDeviceId(jwtToken = token, userId = userId)?.trim() ?: ""
            }
            if (deviceId.isBlank()) {
                Log.w(TAG, "Sync deferred: deviceId unavailable (echo suppression requires a deviceId).")
                return if (runAttemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
            }

            // Phase 1: Push pending local changes in 4 ordered stages
            val pushOutcome = pushLocalChanges(authHeader, deviceId)
            if (pushOutcome.isFatalClientError && runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                Log.e(TAG, "Push failed with client error after $runAttemptCount attempts; stopping retries.")
                return Result.failure()
            }
            if (pushOutcome.shouldRetry) {
                return if (runAttemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
            }

            // Phase 2: Pull cloud deltas with echo suppression
            Log.i(TAG, "Push phase completed. Starting pull sync phase...")
            val pullSucceeded = pullDeltasFromCloud(authHeader, deviceId)
            if (!pullSucceeded) {
                Log.w(TAG, "Pull sync phase encountered errors; scheduling retry.")
                return if (runAttemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
            }

            // Keep map clustering index fresh after sync completes
            try {
                mapClusteringSystem.rebuild()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to rebuild map clustering index after sync: ${e.message}")
            }

            if (pushOutcome.hadSkippedPhotos || pushOutcome.hadThumbnailFollowUpFailure) {
                if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                    Log.e(TAG, "Some uploads kept failing after $runAttemptCount attempts; stopping retries.")
                    return Result.failure()
                }
                Log.w(TAG, "Some uploads or follow-ups failed; scheduling retry.")
                return Result.retry()
            }

            Log.i(TAG, "Sync cycle finished successfully.")
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error executing sync operation: ${e.message}", e)
            if (runAttemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    private fun toLocalFileOrNull(uriStr: String?): File? {
        if (uriStr.isNullOrBlank()) return null
        return try {
            if (uriStr.startsWith("file://")) {
                val path = Uri.parse(uriStr).path ?: return null
                File(path)
            } else if (uriStr.startsWith("content://") || uriStr.startsWith("http://") || uriStr.startsWith("https://")) {
                null
            } else {
                File(uriStr)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun toUploadUri(uriStr: String): Uri {
        val localFile = toLocalFileOrNull(uriStr)
        return if (localFile != null) Uri.fromFile(localFile) else Uri.parse(uriStr)
    }

    private fun currentUtcIsoTimestamp(): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("UTC")
        return formatter.format(Date())
    }

    /**
     * Phase 1: Push pending local changes to /api/sync/push in 4 ordered stages:
     *   1. Clusters add/update
     *   2. Photos add/update
     *   3. Photos delete
     *   4. Clusters delete
     */
    private suspend fun pushLocalChanges(authHeader: String, deviceId: String): PushOutcome {
        val skippedClusterIds = mutableSetOf<Int>()

        // Stage 1: Clusters add/update
        while (true) {
            val batch = photoDao.getPendingClusterUpserts()
                .filter { it.localClusterId !in skippedClusterIds }
                .take(BATCH_SIZE)
            if (batch.isEmpty()) break

            val snapshot = mutableMapOf<Int, Long>()
            val clustersToSend = mutableListOf<ClusterSyncDto>()

            for (cluster in batch) {
                snapshot[cluster.localClusterId] = cluster.localVersion

                val thumbPhoto = cluster.thumbnailId?.let { thumbId ->
                    photoDao.getPhotoById(thumbId)?.takeIf { !it.isDeleted }
                }
                val thumbnailGlobalPhotoId = thumbPhoto?.globalPhotoId
                val thumbnailLocalPhotoId = if (thumbnailGlobalPhotoId == null && thumbPhoto != null) {
                    thumbPhoto.localPhotoId.toString()
                } else {
                    null
                }

                clustersToSend.add(
                    ClusterSyncDto(
                        localId = cluster.localClusterId.toString(),
                        globalClusterId = cluster.globalClusterId,
                        location = cluster.location?.let {
                            LocationSyncDto(
                                latitude = it.latitude,
                                longitude = it.longitude,
                                locationName = it.locationName
                            )
                        },
                        thumbnailPhotoGlobalId = thumbnailGlobalPhotoId,
                        thumbnailPhotoLocalId = thumbnailLocalPhotoId,
                        photoCount = cluster.photoCount,
                        visibility = cluster.visibility.name,
                        publicPhotoCount = cluster.publicPhotoCount,
                        privatePhotoCount = cluster.privatePhotoCount,
                        isDeleted = false,
                        revision = if (cluster.globalClusterId != null) cluster.revision else null
                    )
                )
            }

            Log.d(TAG, "Stage 1: Pushing ${clustersToSend.size} cluster upsert(s)...")
            val pushResponse = syncApi.pushMutations(
                authHeader,
                SyncPushRequest(deviceId = deviceId, clusters = clustersToSend)
            )
            if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                val code = pushResponse.code()
                Log.e(TAG, "Cluster upsert push failed: HTTP $code")
                return PushOutcome(shouldRetry = true, isFatalClientError = isNonRetryableClientError(code))
            }

            val body = pushResponse.body()!!
            val rejectedClusterLocalIds = body.rejectedClusters.orEmpty().mapNotNull { r ->
                Log.w(TAG, "Server rejected cluster mutation: localId=${r.localId}, globalId=${r.globalId}, reason=${r.reason}")
                r.localId?.toIntOrNull()
            }.toSet()
            skippedClusterIds.addAll(rejectedClusterLocalIds)

            reconcileClusters(
                snapshot = snapshot.filterKeys { it !in rejectedClusterLocalIds },
                idMappings = body.clusterIdMappings
            )
        }

        // Stage 2: Photos add/update
        val skippedPhotoIds = mutableSetOf<Int>()
        val clustersNeedingThumbnailSync = mutableSetOf<Int>()

        while (true) {
            val batch = photoDao.getPendingPhotoUpserts()
                .filter { it.localPhotoId !in skippedPhotoIds }
                .take(BATCH_SIZE)
            if (batch.isEmpty()) break

            val snapshot = mutableMapOf<Int, Long>()
            val photosToSend = mutableListOf<PhotoSyncDto>()

            for (photo in batch) {
                val localId = photo.localPhotoId
                var photoUrl = photo.photoUrl
                var previewPhotoUrl = photo.previewPhotoUrl
                var thumbnailPhotoUrl = photo.thumbnailPhotoUrl
                val previewUri = photo.previewPhotoUri
                val thumbnailUri = photo.lowerResolutionPhotoUri
                val previewSize: Long? = toLocalFileOrNull(previewUri)?.takeIf(File::exists)?.length()
                val thumbnailSize: Long? = toLocalFileOrNull(thumbnailUri)?.takeIf(File::exists)?.length()
                val originalSize: Long? = toLocalFileOrNull(photo.photoUri)?.takeIf(File::exists)?.length()

                val needsOriginal = photoUrl.isNullOrBlank()
                val needsPreview = previewPhotoUrl.isNullOrBlank() && !previewUri.isNullOrBlank()
                val needsThumbnail = thumbnailPhotoUrl.isNullOrBlank() && !thumbnailUri.isNullOrBlank()

                var variantUploadFailed = false
                if (needsOriginal || needsPreview || needsThumbnail) {
                    try {
                        Log.d(TAG, "Initiating S3 upload for photo localId=$localId, name=${photo.photoName}")
                        val initResponse = photoApi.initiateUpload(
                            authHeader,
                            InitiateUploadRequest(name = photo.photoName)
                        )
                        if (!initResponse.isSuccessful || initResponse.body() == null) {
                            Log.e(TAG, "Failed to initiate upload for photo $localId: HTTP ${initResponse.code()}")
                            skippedPhotoIds.add(localId)
                            continue
                        }

                        val uploadInfo = initResponse.body()!!
                        if (needsOriginal) {
                            val uploaded = imageUploader.uploadPhotoToPresignedUrl(
                                uploadInfo.presignedUrl,
                                toUploadUri(photo.photoUri)
                            )
                            if (!uploaded) {
                                Log.e(TAG, "Failed to upload image bytes to S3 for photo $localId")
                                skippedPhotoIds.add(localId)
                                continue
                            }
                            photoUrl = uploadInfo.photoUrl
                            photoDao.updateRemoteVariantUrls(
                                localId,
                                photoUrl,
                                previewPhotoUrl,
                                thumbnailPhotoUrl
                            )
                        }

                        var variantUrlsUpdated = false
                        if (needsPreview && !uploadInfo.previewPresignedUrl.isNullOrBlank() && !previewUri.isNullOrBlank()) {
                            val previewUploaded = imageUploader.uploadPhotoToPresignedUrl(
                                uploadInfo.previewPresignedUrl,
                                toUploadUri(previewUri),
                                overrideMimeType = "image/webp"
                            )
                            if (previewUploaded) {
                                previewPhotoUrl = uploadInfo.previewUrl
                                variantUrlsUpdated = true
                            } else {
                                Log.w(TAG, "Failed to upload preview variant for photo $localId; will retry")
                                variantUploadFailed = true
                            }
                        }

                        if (needsThumbnail && !uploadInfo.thumbnailPresignedUrl.isNullOrBlank() && !thumbnailUri.isNullOrBlank()) {
                            val thumbUploaded = imageUploader.uploadPhotoToPresignedUrl(
                                uploadInfo.thumbnailPresignedUrl,
                                toUploadUri(thumbnailUri),
                                overrideMimeType = "image/webp"
                            )
                            if (thumbUploaded) {
                                thumbnailPhotoUrl = uploadInfo.thumbnailUrl
                                variantUrlsUpdated = true
                            } else {
                                Log.w(TAG, "Failed to upload thumbnail variant for photo $localId; will retry")
                                variantUploadFailed = true
                            }
                        }

                        if (variantUrlsUpdated) {
                            photoDao.updateRemoteVariantUrls(
                                localId,
                                photoUrl,
                                previewPhotoUrl,
                                thumbnailPhotoUrl
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error during S3 upload for photo $localId", e)
                        skippedPhotoIds.add(localId)
                        continue
                    }
                }

                // If a variant upload failed, keep the photo PENDING and retry later instead of marking SYNCED
                if (variantUploadFailed) {
                    skippedPhotoIds.add(localId)
                    continue
                }

                // Re-read after upload in case user deleted the photo mid-upload
                val latestPhoto = photoDao.getPhotoById(localId) ?: continue
                if (latestPhoto.isDeleted) continue

                val clusterGlobalId: Long? = when {
                    latestPhoto.clearCluster || latestPhoto.clusterId == null -> null
                    else -> photoDao.getClusterById(latestPhoto.clusterId)?.globalClusterId
                }

                snapshot[localId] = latestPhoto.localVersion
                photosToSend.add(
                    PhotoSyncDto(
                        localId = localId.toString(),
                        globalPhotoId = latestPhoto.globalPhotoId,
                        globalClusterId = clusterGlobalId,
                        name = latestPhoto.photoName,
                        photoUrl = photoUrl,
                        previewUrl = previewPhotoUrl,
                        thumbnailUrl = thumbnailPhotoUrl,
                        takenAt = latestPhoto.takenAt,
                        editedAt = latestPhoto.editedAt,
                        location = latestPhoto.location?.let {
                            LocationSyncDto(
                                latitude = it.latitude,
                                longitude = it.longitude,
                                locationName = it.locationName
                            )
                        },
                        isLocationEdited = latestPhoto.isLocationEdited,
                        isDateEdited = latestPhoto.isDateEdited,
                        originalLatitude = latestPhoto.originalLatitude,
                        originalLongitude = latestPhoto.originalLongitude,
                        originalLocationName = latestPhoto.originalLocationName,
                        originalTakenAt = latestPhoto.originalTakenAt,
                        clearLocation = latestPhoto.clearLocation,
                        clearCluster = latestPhoto.clearCluster,
                        visibility = latestPhoto.visibility.name,
                        size = originalSize,
                        previewSize = previewSize,
                        thumbnailSize = thumbnailSize,
                        isDeleted = false,
                        revision = if (latestPhoto.globalPhotoId != null) latestPhoto.revision else null
                    )
                )
            }

            if (photosToSend.isEmpty()) continue

            Log.d(TAG, "Stage 2: Pushing ${photosToSend.size} photo upsert(s)...")
            val pushResponse = syncApi.pushMutations(
                authHeader,
                SyncPushRequest(deviceId = deviceId, photos = photosToSend)
            )
            if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                val code = pushResponse.code()
                Log.e(TAG, "Photo upsert push failed: HTTP $code")
                return PushOutcome(
                    shouldRetry = true,
                    hadSkippedPhotos = skippedPhotoIds.isNotEmpty(),
                    isFatalClientError = isNonRetryableClientError(code)
                )
            }

            val body = pushResponse.body()!!
            val rejectedPhotoLocalIds = body.rejectedPhotos.orEmpty().mapNotNull { r ->
                Log.w(TAG, "Server rejected photo mutation: localId=${r.localId}, globalId=${r.globalId}, reason=${r.reason}")
                r.localId?.toIntOrNull()
            }.toSet()
            skippedPhotoIds.addAll(rejectedPhotoLocalIds)

            val mappedLocalPhotoIds = reconcilePhotos(
                snapshot = snapshot.filterKeys { it !in rejectedPhotoLocalIds },
                idMappings = body.photoIdMappings
            )

            for (mappedPhotoId in mappedLocalPhotoIds) {
                val photo = photoDao.getPhotoById(mappedPhotoId) ?: continue
                val clusterLocalId = photo.clusterId ?: continue
                val cluster = photoDao.getClusterById(clusterLocalId) ?: continue
                if (!cluster.isDeleted && cluster.globalClusterId != null && cluster.thumbnailId == mappedPhotoId) {
                    clustersNeedingThumbnailSync.add(cluster.localClusterId)
                }
            }
        }

        // Follow-up: sync thumbnailPhotoGlobalId with full cluster metadata
        var hadThumbnailFollowUpFailure = false
        if (clustersNeedingThumbnailSync.isNotEmpty()) {
            val thumbnailUpdates = clustersNeedingThumbnailSync.mapNotNull { localClusterId ->
                val cluster = photoDao.getClusterById(localClusterId) ?: return@mapNotNull null
                if (cluster.isDeleted || cluster.globalClusterId == null) return@mapNotNull null
                val thumbLocalId = cluster.thumbnailId ?: return@mapNotNull null
                val thumbGlobalId = photoDao.getPhotoById(thumbLocalId)?.globalPhotoId ?: return@mapNotNull null
                ClusterSyncDto(
                    localId = cluster.localClusterId.toString(),
                    globalClusterId = cluster.globalClusterId,
                    location = cluster.location?.let {
                        LocationSyncDto(
                            latitude = it.latitude,
                            longitude = it.longitude,
                            locationName = it.locationName
                        )
                    },
                    thumbnailPhotoGlobalId = thumbGlobalId,
                    photoCount = cluster.photoCount,
                    visibility = cluster.visibility.name,
                    publicPhotoCount = cluster.publicPhotoCount,
                    privatePhotoCount = cluster.privatePhotoCount,
                    isDeleted = false,
                    revision = cluster.revision
                )
            }
            if (thumbnailUpdates.isNotEmpty()) {
                Log.d(TAG, "Syncing thumbnailPhotoGlobalId for ${thumbnailUpdates.size} cluster(s)...")
                val thumbResponse = syncApi.pushMutations(
                    authHeader,
                    SyncPushRequest(deviceId = deviceId, clusters = thumbnailUpdates)
                )
                if (!thumbResponse.isSuccessful) {
                    Log.w(TAG, "Cluster thumbnail follow-up push failed: HTTP ${thumbResponse.code()}")
                    hadThumbnailFollowUpFailure = true
                    // Mark clusters back to PENDING so thumbnail gets retried reliably
                    appDatabase.withTransaction {
                        for (localClusterId in clustersNeedingThumbnailSync) {
                            val c = photoDao.getClusterById(localClusterId) ?: continue
                            if (!c.isDeleted) {
                                photoDao.updateCluster(
                                    c.copy(
                                        localVersion = c.localVersion + 1L,
                                        syncStatus = SyncStatus.PENDING
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Stage 3: Photos delete
        while (true) {
            val batch = photoDao.getPendingPhotoDeletes().take(BATCH_SIZE)
            if (batch.isEmpty()) break

            val snapshot = mutableMapOf<Int, Long>()
            val photosToSend = mutableListOf<PhotoSyncDto>()

            for (photo in batch) {
                val localId = photo.localPhotoId
                val globalPhotoId = photo.globalPhotoId
                if (globalPhotoId == null) {
                    val purged = photoDao.purgePhotoIfVersionMatches(localId, photo.localVersion)
                    if (purged > 0) purgeLocalPhotoFiles(photo)
                    continue
                }

                snapshot[localId] = photo.localVersion
                photosToSend.add(
                    PhotoSyncDto(
                        localId = localId.toString(),
                        globalPhotoId = globalPhotoId,
                        isDeleted = true
                    )
                )
            }

            if (photosToSend.isEmpty()) continue

            Log.d(TAG, "Stage 3: Pushing ${photosToSend.size} photo delete(s)...")
            val pushResponse = syncApi.pushMutations(
                authHeader,
                SyncPushRequest(deviceId = deviceId, photos = photosToSend)
            )
            if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                val code = pushResponse.code()
                Log.e(TAG, "Photo delete push failed: HTTP $code")
                return PushOutcome(
                    shouldRetry = true,
                    hadSkippedPhotos = skippedPhotoIds.isNotEmpty(),
                    hadThumbnailFollowUpFailure = hadThumbnailFollowUpFailure,
                    isFatalClientError = isNonRetryableClientError(code)
                )
            }

            val filesToPurge = mutableListOf<PhotoEntity>()
            appDatabase.withTransaction {
                for ((localId, snapshotVersion) in snapshot) {
                    val current = photoDao.getPhotoById(localId) ?: continue
                    if (current.localVersion == snapshotVersion) {
                        filesToPurge.add(current)
                        photoDao.purgePhotoIfVersionMatches(localId, snapshotVersion)
                    }
                }
            }
            filesToPurge.forEach { purgeLocalPhotoFiles(it) }
        }

        // Stage 4: Clusters delete (only empty clusters should ever be pending delete)
        val skippedClusterDeleteIds = mutableSetOf<Int>()
        while (true) {
            val batch = photoDao.getPendingClusterDeletes()
                .filter { it.localClusterId !in skippedClusterDeleteIds }
                .take(BATCH_SIZE)
            if (batch.isEmpty()) break

            val snapshot = mutableMapOf<Int, Long>()
            val clustersToSend = mutableListOf<ClusterSyncDto>()

            for (cluster in batch) {
                val localId = cluster.localClusterId
                // Guard: never delete a cluster that still has local active photos
                if (photoDao.getPhotoCountForCluster(localId) > 0) {
                    photoDao.recalculateOrPurgeClustersAfterPull(listOf(localId))
                    val refreshed = photoDao.getClusterById(localId)
                    if (refreshed != null) {
                        photoDao.updateCluster(refreshed.copy(isDeleted = false, syncStatus = SyncStatus.PENDING))
                    }
                    skippedClusterDeleteIds.add(localId)
                    continue
                }
                val globalClusterId = cluster.globalClusterId
                if (globalClusterId == null) {
                    photoDao.purgeClusterIfVersionMatches(localId, cluster.localVersion)
                    continue
                }

                snapshot[localId] = cluster.localVersion
                clustersToSend.add(
                    ClusterSyncDto(
                        localId = localId.toString(),
                        globalClusterId = globalClusterId,
                        isDeleted = true
                    )
                )
            }

            if (clustersToSend.isEmpty()) continue

            Log.d(TAG, "Stage 4: Pushing ${clustersToSend.size} cluster delete(s)...")
            val pushResponse = syncApi.pushMutations(
                authHeader,
                SyncPushRequest(deviceId = deviceId, clusters = clustersToSend)
            )
            if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                val code = pushResponse.code()
                Log.e(TAG, "Cluster delete push failed: HTTP $code")
                return PushOutcome(
                    shouldRetry = true,
                    hadSkippedPhotos = skippedPhotoIds.isNotEmpty(),
                    hadThumbnailFollowUpFailure = hadThumbnailFollowUpFailure,
                    isFatalClientError = isNonRetryableClientError(code)
                )
            }

            val rejectedIds = pushResponse.body()!!.rejectedClusters.orEmpty()
                .mapNotNull { r ->
                    Log.w(TAG, "Server rejected cluster delete: localId=${r.localId}, globalId=${r.globalId}, reason=${r.reason}")
                    val id = r.localId?.toIntOrNull()
                    if (id != null && r.reason != "CLUSTER_DELETED" && r.reason != "CLUSTER_NOT_FOUND") {
                        id
                    } else {
                        null
                    }
                }
                .toSet()
            skippedClusterDeleteIds.addAll(rejectedIds)

            appDatabase.withTransaction {
                for ((localId, snapshotVersion) in snapshot) {
                    if (localId in rejectedIds) continue
                    photoDao.purgeClusterIfVersionMatches(localId, snapshotVersion)
                }
            }
        }

        Log.i(TAG, "All pending push stages completed.")
        return PushOutcome(
            shouldRetry = false,
            hadSkippedPhotos = skippedPhotoIds.isNotEmpty(),
            hadThumbnailFollowUpFailure = hadThumbnailFollowUpFailure
        )
    }

    private suspend fun reconcileClusters(
        snapshot: Map<Int, Long>,
        idMappings: List<SyncIdMappingDto>
    ) {
        if (snapshot.isEmpty()) return

        val mappingByLocalId = idMappings.mapNotNull { mapping ->
            val localId = mapping.localId?.toIntOrNull()
            val globalId = mapping.globalId
            if (localId != null && globalId != null) localId to mapping else null
        }.toMap()

        appDatabase.withTransaction {
            for ((localClusterId, snapshotVersion) in snapshot) {
                val current = photoDao.getClusterById(localClusterId) ?: continue
                val mapping = mappingByLocalId[localClusterId]
                val mappedGlobalId = mapping?.globalId

                // Never mark a newly created row SYNCED without a globalClusterId
                if (mappedGlobalId == null && current.globalClusterId == null) {
                    Log.w(TAG, "Cluster localClusterId=$localClusterId received no globalId mapping; keeping PENDING")
                    continue
                }

                if (current.localVersion == snapshotVersion) {
                    photoDao.markClusterSyncedIfVersionMatches(
                        localClusterId = localClusterId,
                        snapshotVersion = snapshotVersion,
                        globalClusterId = mappedGlobalId
                    )
                } else if (mappedGlobalId != null) {
                    photoDao.updateClusterGlobalId(localClusterId, mappedGlobalId)
                }

                val effectiveGlobalId = mappedGlobalId ?: current.globalClusterId
                if (effectiveGlobalId != null) {
                    mapping?.revision?.let { photoDao.updateClusterRevision(effectiveGlobalId, it) }
                    if (mappedGlobalId != null) {
                        photoDao.propagateGlobalClusterIdToPhotos(localClusterId, mappedGlobalId)
                    }
                }
            }
        }
    }

    private suspend fun reconcilePhotos(
        snapshot: Map<Int, Long>,
        idMappings: List<SyncIdMappingDto>
    ): Set<Int> {
        if (snapshot.isEmpty()) return emptySet()

        val mappingByLocalId = idMappings.mapNotNull { mapping ->
            val localId = mapping.localId?.toIntOrNull()
            val globalId = mapping.globalId
            if (localId != null && globalId != null) localId to mapping else null
        }.toMap()

        val mappedLocalPhotoIds = mutableSetOf<Int>()
        appDatabase.withTransaction {
            for ((localPhotoId, snapshotVersion) in snapshot) {
                val current = photoDao.getPhotoById(localPhotoId) ?: continue
                val mapping = mappingByLocalId[localPhotoId]
                val mappedGlobalId = mapping?.globalId

                // Never mark a newly created row SYNCED without a globalPhotoId
                if (mappedGlobalId == null && current.globalPhotoId == null) {
                    Log.w(TAG, "Photo localPhotoId=$localPhotoId received no globalId mapping; keeping PENDING")
                    continue
                }

                if (current.localVersion == snapshotVersion) {
                    photoDao.markPhotoSyncedIfVersionMatches(
                        localPhotoId = localPhotoId,
                        snapshotVersion = snapshotVersion,
                        globalPhotoId = mappedGlobalId
                    )
                } else if (mappedGlobalId != null) {
                    photoDao.updatePhotoGlobalId(localPhotoId, mappedGlobalId)
                }

                val effectiveGlobalId = mappedGlobalId ?: current.globalPhotoId
                if (effectiveGlobalId != null) {
                    mapping?.revision?.let { photoDao.updatePhotoRevision(effectiveGlobalId, it) }
                }

                if (mappedGlobalId != null) {
                    mappedLocalPhotoIds.add(localPhotoId)
                }
            }
        }
        return mappedLocalPhotoIds
    }

    private fun purgeLocalPhotoFiles(photo: PhotoEntity?) {
        toLocalFileOrNull(photo?.photoUri)?.let { f ->
            try {
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
        toLocalFileOrNull(photo?.previewPhotoUri)?.let { f ->
            try {
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
        toLocalFileOrNull(photo?.lowerResolutionPhotoUri)?.let { f ->
            try {
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
    }

    private suspend fun downloadVariantsForPhoto(
        p: PhotoDeltaDto,
        picturesDir: File,
        previewsDir: File,
        thumbnailsDir: File
    ): DownloadedPhotoPaths {
        val globalPhotoId = p.photoId
        val safeName = (p.name ?: "photo").replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        val fileName = "PinPic-Pull-$globalPhotoId-$safeName.jpg"
        val destFile = File(picturesDir, fileName)
        val previewFile = File(previewsDir, "prev_pull_${globalPhotoId}.webp")
        val thumbnailFile = File(thumbnailsDir, "thumb_pull_${globalPhotoId}.webp")

        var photoDownloaded = p.photoUrl.isNullOrBlank()
        p.photoUrl?.let { url ->
            photoDownloaded = imageDownloader.downloadPhotoToFile(url, destFile) && destFile.exists()
        }
        var localPreviewPath: String? = null
        p.previewUrl?.let { url ->
            if (imageDownloader.downloadPhotoToFile(url, previewFile) && previewFile.exists()) {
                localPreviewPath = previewFile.absolutePath
            }
        }
        var localThumbnailPath: String? = null
        p.thumbnailUrl?.let { url ->
            if (imageDownloader.downloadPhotoToFile(url, thumbnailFile) && thumbnailFile.exists()) {
                localThumbnailPath = thumbnailFile.absolutePath
            }
        }
        return DownloadedPhotoPaths(
            photoPath = destFile.absolutePath,
            previewPath = localPreviewPath,
            thumbnailPath = localThumbnailPath,
            photoDownloaded = photoDownloaded
        )
    }

    private suspend fun pullDeltasFromCloud(authHeader: String, deviceId: String): Boolean {
        val pullBatchSize = 100
        val picturesDir = (applicationContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            ?: applicationContext.filesDir).apply { mkdirs() }
        val previewsDir = File(applicationContext.filesDir, "previews").apply { mkdirs() }
        val thumbnailsDir = File(applicationContext.filesDir, "thumbnails").apply { mkdirs() }
        val userId = dataStoreManager.userIdFlow.first() ?: "unknown"
        var hasResetOnce = false
        // Lifted across pagination pages so cluster thumbnails arriving on a later page still resolve
        val pendingClusterThumbnails = mutableMapOf<Long, Long>()

        while (true) {
            val currentCursor = dataStoreManager.lastSyncedRevisionFlow.first()
            Log.d(TAG, "Pulling deltas from cloud since revision=$currentCursor with batchSize=$pullBatchSize")

            val pullResponse = try {
                syncApi.pullDeltas(
                    bearerToken = authHeader,
                    cursor = currentCursor,
                    limit = pullBatchSize,
                    deviceId = deviceId
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Delta pull request failed: ${e.message}", e)
                return false
            }

            if (!pullResponse.isSuccessful || pullResponse.body() == null) {
                Log.e(TAG, "Delta pull returned HTTP ${pullResponse.code()}")
                return false
            }

            val body = pullResponse.body()!!
            if (body.resetRequired) {
                Log.w(TAG, "Server requested sync reset. Clearing local cache and restarting from cursor 0...")
                appDatabase.clearAllTables()
                picturesDir.listFiles()
                    ?.filter { it.name.startsWith("PinPic-Pull-") }
                    ?.forEach { it.delete() }
                previewsDir.listFiles()?.forEach { it.delete() }
                thumbnailsDir.listFiles()?.forEach { it.delete() }
                pendingClusterThumbnails.clear()
                mapClusteringSystem.clear()
                dataStoreManager.saveLastSyncedRevision(0L)
                if (hasResetOnce) {
                    Log.e(TAG, "Server requested reset twice in one sync cycle. Aborting pull.")
                    return false
                }
                hasResetOnce = true
                continue
            }

            val clusters = body.clusters
            val photos = body.photos

            if (clusters.isEmpty() && photos.isEmpty()) {
                if (body.nextCursor > currentCursor) {
                    dataStoreManager.saveLastSyncedRevision(body.nextCursor)
                }
                if (body.hasMore && body.nextCursor > currentCursor) {
                    continue
                }
                Log.i(TAG, "No new deltas from cloud.")
                return true
            }

            Log.i(TAG, "Applying ${clusters.size} cluster deltas and ${photos.size} photo deltas.")

            // Pre-download variants for new external photos outside the DB transaction
            val downloadedByGlobalId = mutableMapOf<Long, DownloadedPhotoPaths>()
            var batchHadDownloadFailure = false
            for (p in photos) {
                if (p.isEcho || p.isDeleted) continue
                val existing = photoDao.getPhotoByGlobalPhotoId(p.photoId)
                if (existing != null) continue
                try {
                    val paths = downloadVariantsForPhoto(
                        p = p,
                        picturesDir = picturesDir,
                        previewsDir = previewsDir,
                        thumbnailsDir = thumbnailsDir
                    )
                    if (paths.photoDownloaded) {
                        downloadedByGlobalId[p.photoId] = paths
                    } else {
                        Log.w(TAG, "Original download failed for pulled photo ${p.photoId}; deferring cursor advance")
                        batchHadDownloadFailure = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error downloading variants for photo ${p.photoId}: ${e.message}", e)
                    batchHadDownloadFailure = true
                }
            }

            val filesToPurge = mutableListOf<PhotoEntity>()
            var batchHadApplyError = false

            appDatabase.withTransaction {
                val affectedLocalClusterIds = mutableSetOf<Int>()

                // 1. Process Clusters
                for (c in clusters) {
                    try {
                        val globalClusterId = c.clusterId
                        val existing = photoDao.getClusterByGlobalClusterId(globalClusterId)

                        if (c.isDeleted) {
                            pendingClusterThumbnails.remove(globalClusterId)
                            if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    photoDao.updateClusterRevision(globalClusterId, c.revision)
                                } else {
                                    photoDao.unlinkAllPhotosFromCluster(existing.localClusterId)
                                    photoDao.purgeClusterById(existing.localClusterId)
                                }
                            }
                        } else if (c.isEcho) {
                            if (existing != null) {
                                photoDao.updateClusterRevision(globalClusterId, c.revision)
                            }
                        } else {
                            val visibility = when (c.visibility) {
                                "PUBLIC" -> Visibility.PUBLIC
                                else -> Visibility.PRIVATE
                            }
                            val clusterLocation = c.location?.let {
                                Location(
                                    latitude = it.latitude ?: 0.0,
                                    longitude = it.longitude ?: 0.0,
                                    locationName = it.locationName ?: "Unknown Location",
                                    isEdited = false
                                )
                            }
                            val explicitThumbCleared = c.thumbnailCleared == true || c.thumbnailPhotoId == null
                            val resolvedThumbLocalId = c.thumbnailPhotoId?.let { thumbGlobalId ->
                                photoDao.getPhotoByGlobalPhotoId(thumbGlobalId)?.localPhotoId
                            }

                            var shouldResolveThumb = false
                            val localClusterId = if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    photoDao.updateClusterRevision(globalClusterId, c.revision)
                                    existing.localClusterId
                                } else {
                                    val nextThumbId = when {
                                        explicitThumbCleared -> null
                                        resolvedThumbLocalId != null -> resolvedThumbLocalId
                                        else -> existing.thumbnailId
                                    }
                                    photoDao.updateCluster(
                                        existing.copy(
                                            location = clusterLocation,
                                            thumbnailId = nextThumbId,
                                            photoCount = c.photoCount ?: 0,
                                            visibility = visibility,
                                            publicPhotoCount = c.publicPhotoCount ?: 0,
                                            privatePhotoCount = c.privatePhotoCount ?: 0,
                                            revision = c.revision,
                                            isDeleted = false,
                                            syncStatus = SyncStatus.SYNCED
                                        )
                                    )
                                    shouldResolveThumb = true
                                    existing.localClusterId
                                }
                            } else {
                                shouldResolveThumb = true
                                photoDao.insertCluster(
                                    ClusterEntity(
                                        globalClusterId = globalClusterId,
                                        location = clusterLocation,
                                        thumbnailId = resolvedThumbLocalId,
                                        photoCount = c.photoCount ?: 0,
                                        visibility = visibility,
                                        publicPhotoCount = c.publicPhotoCount ?: 0,
                                        privatePhotoCount = c.privatePhotoCount ?: 0,
                                        revision = c.revision,
                                        isDeleted = false,
                                        localVersion = 0L,
                                        syncStatus = SyncStatus.SYNCED
                                    )
                                ).toInt()
                            }

                            if (shouldResolveThumb && c.thumbnailPhotoId != null && resolvedThumbLocalId == null) {
                                pendingClusterThumbnails[globalClusterId] = c.thumbnailPhotoId
                            } else if (shouldResolveThumb && explicitThumbCleared) {
                                pendingClusterThumbnails.remove(globalClusterId)
                            }

                            // Only re-link non-deleted photos if this local cluster itself is not soft-deleted
                            val refreshedCluster = photoDao.getClusterById(localClusterId)
                            if (refreshedCluster != null && !refreshedCluster.isDeleted) {
                                photoDao.linkPhotosToLocalCluster(globalClusterId, localClusterId)
                                affectedLocalClusterIds.add(localClusterId)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error applying cluster delta ${c.clusterId}: ${e.message}", e)
                        batchHadApplyError = true
                    }
                }

                // 2. Process Photos
                for (p in photos) {
                    try {
                        val globalPhotoId = p.photoId
                        val existing = photoDao.getPhotoByGlobalPhotoId(globalPhotoId)

                        if (p.isDeleted) {
                            if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    photoDao.updatePhotoRevision(globalPhotoId, p.revision)
                                } else {
                                    existing.clusterId?.let { affectedLocalClusterIds.add(it) }
                                    filesToPurge.add(existing)
                                    photoDao.purgePhotoById(existing.localPhotoId)
                                }
                            }
                        } else if (p.isEcho) {
                            if (existing != null) {
                                photoDao.updatePhotoRevision(globalPhotoId, p.revision)
                            }
                        } else {
                            val clusterCleared = p.clusterCleared == true
                            val locationCleared = p.locationCleared == true
                            val origLocCleared = p.originalLocationCleared == true
                            val origTakenCleared = p.originalTakenAtCleared == true

                            val clusterLocalId = if (clusterCleared || p.clusterId == null) {
                                null
                            } else {
                                photoDao.getClusterByGlobalClusterId(p.clusterId)?.takeIf { !it.isDeleted }?.localClusterId
                            }
                            val visibility = when (p.visibility) {
                                "PUBLIC" -> Visibility.PUBLIC
                                else -> Visibility.PRIVATE
                            }
                            val pulledLocation = if (locationCleared || p.location == null) {
                                null
                            } else {
                                Location(
                                    latitude = p.location.latitude ?: 0.0,
                                    longitude = p.location.longitude ?: 0.0,
                                    locationName = p.location.locationName ?: "Unknown Location",
                                    isEdited = p.isLocationEdited ?: false
                                )
                            }

                            if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    photoDao.updatePhotoRevision(globalPhotoId, p.revision)
                                } else {
                                    val oldClusterId = existing.clusterId
                                    val updated = existing.copy(
                                        photoName = p.name ?: existing.photoName,
                                        globalClusterId = if (clusterCleared) null else p.clusterId,
                                        clusterId = if (clusterCleared) null else clusterLocalId,
                                        photoUrl = p.photoUrl ?: existing.photoUrl,
                                        previewPhotoUrl = p.previewUrl ?: existing.previewPhotoUrl,
                                        thumbnailPhotoUrl = p.thumbnailUrl ?: existing.thumbnailPhotoUrl,
                                        takenAt = p.takenAt ?: existing.takenAt,
                                        editedAt = p.editedAt ?: existing.editedAt,
                                        location = pulledLocation,
                                        isLocationEdited = p.isLocationEdited ?: existing.isLocationEdited,
                                        isDateEdited = p.isDateEdited ?: existing.isDateEdited,
                                        originalLatitude = if (origLocCleared) null else p.originalLatitude,
                                        originalLongitude = if (origLocCleared) null else p.originalLongitude,
                                        originalLocationName = if (origLocCleared) null else p.originalLocationName,
                                        originalTakenAt = if (origTakenCleared) null else p.originalTakenAt,
                                        clearLocation = false,
                                        clearCluster = false,
                                        visibility = visibility,
                                        revision = p.revision,
                                        syncStatus = SyncStatus.SYNCED
                                    )
                                    photoDao.updatePhoto(updated)
                                    if (oldClusterId != null && oldClusterId != updated.clusterId) {
                                        affectedLocalClusterIds.add(oldClusterId)
                                    }
                                    updated.clusterId?.let { affectedLocalClusterIds.add(it) }
                                }
                            } else {
                                val downloaded = downloadedByGlobalId[globalPhotoId]
                                if (downloaded == null && !p.photoUrl.isNullOrBlank()) {
                                    continue
                                }
                                val currentDateStr = currentUtcIsoTimestamp()
                                val safeName = (p.name ?: "photo").replace("[^a-zA-Z0-9._-]".toRegex(), "_")
                                val fallbackPath = File(picturesDir, "PinPic-Pull-$globalPhotoId-$safeName.jpg").absolutePath

                                val newPhoto = PhotoEntity(
                                    globalPhotoId = globalPhotoId,
                                    globalClusterId = if (clusterCleared) null else p.clusterId,
                                    clusterId = clusterLocalId,
                                    photoName = p.name ?: "Untitled",
                                    photoUri = downloaded?.photoPath ?: fallbackPath,
                                    previewPhotoUri = downloaded?.previewPath,
                                    lowerResolutionPhotoUri = downloaded?.thumbnailPath,
                                    photoUrl = p.photoUrl,
                                    previewPhotoUrl = p.previewUrl,
                                    thumbnailPhotoUrl = p.thumbnailUrl,
                                    takenAt = p.takenAt ?: currentDateStr,
                                    editedAt = p.editedAt ?: currentDateStr,
                                    location = pulledLocation,
                                    isLocationEdited = p.isLocationEdited ?: false,
                                    isDateEdited = p.isDateEdited ?: false,
                                    originalLatitude = if (origLocCleared) null else p.originalLatitude,
                                    originalLongitude = if (origLocCleared) null else p.originalLongitude,
                                    originalLocationName = if (origLocCleared) null else p.originalLocationName,
                                    originalTakenAt = if (origTakenCleared) null else p.originalTakenAt,
                                    visibility = visibility,
                                    userId = userId,
                                    revision = p.revision,
                                    localVersion = 0L,
                                    syncStatus = SyncStatus.SYNCED
                                )
                                photoDao.insertPhoto(newPhoto)
                                clusterLocalId?.let { affectedLocalClusterIds.add(it) }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error applying photo delta ${p.photoId}: ${e.message}", e)
                        batchHadApplyError = true
                    }
                }

                // 3. Resolve cluster thumbnailIds (including across pagination pages)
                val resolvedThumbClusters = mutableListOf<Long>()
                for ((globalClusterId, globalThumbId) in pendingClusterThumbnails) {
                    val thumbLocalId = photoDao.getPhotoByGlobalPhotoId(globalThumbId)?.takeIf { !it.isDeleted }?.localPhotoId
                        ?: continue
                    val cluster = photoDao.getClusterByGlobalClusterId(globalClusterId) ?: run {
                        resolvedThumbClusters.add(globalClusterId)
                        continue
                    }
                    if (!cluster.isDeleted && cluster.syncStatus != SyncStatus.PENDING && cluster.thumbnailId != thumbLocalId) {
                        photoDao.updateCluster(cluster.copy(thumbnailId = thumbLocalId))
                    }
                    resolvedThumbClusters.add(globalClusterId)
                }
                resolvedThumbClusters.forEach { pendingClusterThumbnails.remove(it) }

                // 4. Recalculate stats or purge empty clusters without bumping localVersion
                if (affectedLocalClusterIds.isNotEmpty()) {
                    photoDao.recalculateOrPurgeClustersAfterPull(affectedLocalClusterIds.toList())
                }
            }

            filesToPurge.forEach { purgeLocalPhotoFiles(it) }

            // Do not advance cursor if any download or DB apply error occurred in this batch
            if (batchHadDownloadFailure || batchHadApplyError) {
                return false
            }

            if (body.nextCursor <= currentCursor && body.hasMore) {
                Log.w(TAG, "Pull cursor did not advance (cursor=$currentCursor, nextCursor=${body.nextCursor}); breaking loop")
                return true
            }
            dataStoreManager.saveLastSyncedRevision(body.nextCursor)

            if (!body.hasMore) {
                return true
            }
        }
    }

    private fun isNonRetryableClientError(code: Int): Boolean {
        return code in 400..499 && code != 401 && code != 408 && code != 429
    }

    companion object {
        const val UNIQUE_WORK_NAME = "PinPicSyncWork"
        private const val TAG = "SyncWorker"
        private const val NOTIFICATION_ID = 1001
        private const val BATCH_SIZE = 50
        private const val MAX_RETRY_ATTEMPTS = 5
    }
}
