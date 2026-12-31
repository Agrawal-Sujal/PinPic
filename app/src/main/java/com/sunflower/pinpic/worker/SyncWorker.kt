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
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private val dataStoreManager: DataStoreManager
) : CoroutineWorker(appContext, workerParams) {

    private data class PushOutcome(
        val shouldRetry: Boolean,
        val hadSkippedPhotos: Boolean = false,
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
        Log.i(TAG, "Starting background sync cycle (state-based, mirroring web)...")
        return try {
            val token = dataStoreManager.jwtTokenFlow.first()
            if (token.isNullOrBlank()) {
                Log.w(TAG, "Sync deferred: No auth token found in DataStore.")
                return Result.success()
            }
            val authHeader = "Bearer $token"
            val deviceId = dataStoreManager.deviceIdFlow.first() ?: ""

            // Phase 1: Push pending local changes in 4 ordered stages
            val pushOutcome = pushLocalChanges(authHeader, deviceId)
            if (pushOutcome.isFatalClientError && runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                Log.e(TAG, "Push failed with client error after $runAttemptCount attempts; stopping retries.")
                return Result.failure()
            }
            if (pushOutcome.shouldRetry) {
                return Result.retry()
            }

            // Phase 2: Pull cloud deltas with echo suppression
            Log.i(TAG, "Push phase completed. Starting pull sync phase...")
            val pullSucceeded = pullDeltasFromCloud(authHeader, deviceId)
            if (!pullSucceeded) {
                Log.w(TAG, "Pull sync phase encountered errors; scheduling retry.")
                return Result.retry()
            }

            if (pushOutcome.hadSkippedPhotos) {
                if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                    Log.e(TAG, "Some photo uploads kept failing after $runAttemptCount attempts; stopping retries.")
                    return Result.failure()
                }
                Log.w(TAG, "Some photo uploads were skipped due to errors; scheduling retry.")
                return Result.retry()
            }

            Log.i(TAG, "Sync cycle finished successfully.")
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error executing sync operation: ${e.message}", e)
            Result.retry()
        }
    }

    /**
     * Phase 1: Push pending local changes to /api/sync/push in 4 ordered stages:
     *   1. Clusters add/update
     *   2. Photos add/update
     *   3. Photos delete
     *   4. Clusters delete
     * Each batch sends at most 50 unique rows and snapshots localVersion so concurrent
     * local edits stay PENDING instead of being marked SYNCED or deleted.
     */
    private suspend fun pushLocalChanges(authHeader: String, deviceId: String): PushOutcome {
        // Stage 1: Clusters add/update
        while (true) {
            val batch = photoDao.getPendingClusterUpserts().take(BATCH_SIZE)
            if (batch.isEmpty()) break

            val snapshot = mutableMapOf<Int, Long>()
            val clustersToSend = mutableListOf<ClusterSyncDto>()

            for (cluster in batch) {
                snapshot[cluster.localClusterId] = cluster.localVersion

                val thumbnailGlobalPhotoId = cluster.thumbnailId?.let { thumbId ->
                    photoDao.getPhotoById(thumbId)?.globalPhotoId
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
                        photoCount = cluster.photoCount,
                        visibility = cluster.visibility.name,
                        publicPhotoCount = cluster.publicPhotoCount,
                        privatePhotoCount = cluster.privatePhotoCount,
                        isDeleted = false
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

            reconcileClusters(
                snapshot = snapshot,
                idMappings = pushResponse.body()!!.clusterIdMappings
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
                val previewSize: Long? = previewUri?.let { File(it).takeIf(File::exists)?.length() }
                val thumbnailSize: Long? = thumbnailUri?.let { File(it).takeIf(File::exists)?.length() }
                val originalSize: Long? = File(photo.photoUri).takeIf(File::exists)?.length()

                val needsOriginal = photoUrl.isNullOrBlank()
                val needsPreview = previewPhotoUrl.isNullOrBlank() && !previewUri.isNullOrBlank()
                val needsThumbnail = thumbnailPhotoUrl.isNullOrBlank() && !thumbnailUri.isNullOrBlank()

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
                                Uri.parse(photo.photoUri)
                            )
                            if (!uploaded) {
                                Log.e(TAG, "Failed to upload image bytes to S3 for photo $localId")
                                skippedPhotoIds.add(localId)
                                continue
                            }
                            photoUrl = uploadInfo.photoUrl
                            // Persist original URL immediately without bumping localVersion or changing syncStatus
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
                                Uri.fromFile(File(previewUri)),
                                overrideMimeType = "image/webp"
                            )
                            if (previewUploaded) {
                                previewPhotoUrl = uploadInfo.previewUrl
                                variantUrlsUpdated = true
                            } else {
                                Log.w(TAG, "Failed to upload preview variant for photo $localId; will retry on next sync")
                            }
                        }

                        if (needsThumbnail && !uploadInfo.thumbnailPresignedUrl.isNullOrBlank() && !thumbnailUri.isNullOrBlank()) {
                            val thumbUploaded = imageUploader.uploadPhotoToPresignedUrl(
                                uploadInfo.thumbnailPresignedUrl,
                                Uri.fromFile(File(thumbnailUri)),
                                overrideMimeType = "image/webp"
                            )
                            if (thumbUploaded) {
                                thumbnailPhotoUrl = uploadInfo.thumbnailUrl
                                variantUrlsUpdated = true
                            } else {
                                Log.w(TAG, "Failed to upload thumbnail variant for photo $localId; will retry on next sync")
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
                        Log.d(TAG, "S3 upload step completed for photo $localId, photoUrl=$photoUrl")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error during S3 upload for photo $localId", e)
                        skippedPhotoIds.add(localId)
                        continue
                    }
                }

                val clusterGlobalId = photo.clusterId?.let { clusterLocalId ->
                    photoDao.getClusterById(clusterLocalId)?.globalClusterId
                } ?: photo.globalClusterId

                snapshot[localId] = photo.localVersion
                photosToSend.add(
                    PhotoSyncDto(
                        localId = localId.toString(),
                        globalPhotoId = photo.globalPhotoId,
                        globalClusterId = clusterGlobalId,
                        name = photo.photoName,
                        photoUrl = photoUrl,
                        previewUrl = previewPhotoUrl,
                        thumbnailUrl = thumbnailPhotoUrl,
                        takenAt = photo.takenAt,
                        editedAt = photo.editedAt,
                        location = photo.location?.let {
                            LocationSyncDto(
                                latitude = it.latitude,
                                longitude = it.longitude,
                                locationName = it.locationName
                            )
                        },
                        isLocationEdited = photo.isLocationEdited,
                        isDateEdited = photo.isDateEdited,
                        originalLatitude = photo.originalLatitude,
                        originalLongitude = photo.originalLongitude,
                        originalLocationName = photo.originalLocationName,
                        originalTakenAt = photo.originalTakenAt,
                        clearLocation = photo.clearLocation,
                        clearCluster = photo.clearCluster,
                        visibility = photo.visibility.name,
                        size = originalSize,
                        previewSize = previewSize,
                        thumbnailSize = thumbnailSize,
                        isDeleted = false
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

            val mappedLocalPhotoIds = reconcilePhotos(
                snapshot = snapshot,
                idMappings = pushResponse.body()!!.photoIdMappings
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

        // Follow-up: sync thumbnailPhotoGlobalId for clusters whose thumbnail photo just received a globalPhotoId
        if (clustersNeedingThumbnailSync.isNotEmpty()) {
            val thumbnailUpdates = clustersNeedingThumbnailSync.mapNotNull { localClusterId ->
                val cluster = photoDao.getClusterById(localClusterId) ?: return@mapNotNull null
                if (cluster.isDeleted || cluster.globalClusterId == null) return@mapNotNull null
                val thumbLocalId = cluster.thumbnailId ?: return@mapNotNull null
                val thumbGlobalId = photoDao.getPhotoById(thumbLocalId)?.globalPhotoId ?: return@mapNotNull null
                ClusterSyncDto(
                    localId = cluster.localClusterId.toString(),
                    globalClusterId = cluster.globalClusterId,
                    thumbnailPhotoGlobalId = thumbGlobalId,
                    isDeleted = false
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
                    purgeLocalPhotoFiles(photo)
                    photoDao.purgePhotoById(localId)
                    continue
                }

                snapshot[localId] = photo.localVersion
                photosToSend.add(
                    PhotoSyncDto(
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

        // Stage 4: Clusters delete
        while (true) {
            val batch = photoDao.getPendingClusterDeletes().take(BATCH_SIZE)
            if (batch.isEmpty()) break

            val snapshot = mutableMapOf<Int, Long>()
            val clustersToSend = mutableListOf<ClusterSyncDto>()

            for (cluster in batch) {
                val localId = cluster.localClusterId
                val globalClusterId = cluster.globalClusterId
                if (globalClusterId == null) {
                    photoDao.purgeClusterById(localId)
                    continue
                }

                snapshot[localId] = cluster.localVersion
                clustersToSend.add(
                    ClusterSyncDto(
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
                    isFatalClientError = isNonRetryableClientError(code)
                )
            }

            appDatabase.withTransaction {
                for ((localId, snapshotVersion) in snapshot) {
                    photoDao.purgeClusterIfVersionMatches(localId, snapshotVersion)
                }
            }
        }

        Log.i(TAG, "All pending push stages completed.")
        return PushOutcome(shouldRetry = false, hadSkippedPhotos = skippedPhotoIds.isNotEmpty())
    }

    private suspend fun reconcileClusters(
        snapshot: Map<Int, Long>,
        idMappings: List<SyncIdMappingDto>
    ) {
        if (snapshot.isEmpty()) return

        val globalIdByLocalId = idMappings.mapNotNull { mapping ->
            val localId = mapping.localId?.toIntOrNull()
            val globalId = mapping.globalId
            if (localId != null && globalId != null) localId to globalId else null
        }.toMap()

        appDatabase.withTransaction {
            for ((localClusterId, snapshotVersion) in snapshot) {
                val current = photoDao.getClusterById(localClusterId) ?: continue
                val mappedGlobalId = globalIdByLocalId[localClusterId]

                if (current.localVersion == snapshotVersion) {
                    photoDao.markClusterSyncedIfVersionMatches(
                        localClusterId = localClusterId,
                        snapshotVersion = snapshotVersion,
                        globalClusterId = mappedGlobalId
                    )
                } else if (mappedGlobalId != null) {
                    // User edited the cluster during push: save globalId while keeping PENDING
                    photoDao.updateClusterGlobalId(localClusterId, mappedGlobalId)
                }

                if (mappedGlobalId != null) {
                    // Propagate globalClusterId to linked photos without bumping localVersion/syncStatus
                    photoDao.propagateGlobalClusterIdToPhotos(localClusterId, mappedGlobalId)
                }
            }
        }
    }

    private suspend fun reconcilePhotos(
        snapshot: Map<Int, Long>,
        idMappings: List<SyncIdMappingDto>
    ): Set<Int> {
        if (snapshot.isEmpty()) return emptySet()

        val globalIdByLocalId = idMappings.mapNotNull { mapping ->
            val localId = mapping.localId?.toIntOrNull()
            val globalId = mapping.globalId
            if (localId != null && globalId != null) localId to globalId else null
        }.toMap()

        val mappedLocalPhotoIds = mutableSetOf<Int>()
        appDatabase.withTransaction {
            for ((localPhotoId, snapshotVersion) in snapshot) {
                val current = photoDao.getPhotoById(localPhotoId) ?: continue
                val mappedGlobalId = globalIdByLocalId[localPhotoId]

                if (current.localVersion == snapshotVersion) {
                    photoDao.markPhotoSyncedIfVersionMatches(
                        localPhotoId = localPhotoId,
                        snapshotVersion = snapshotVersion,
                        globalPhotoId = mappedGlobalId
                    )
                } else if (mappedGlobalId != null) {
                    // User edited the photo during push: save globalId while keeping PENDING
                    photoDao.updatePhotoGlobalId(localPhotoId, mappedGlobalId)
                }

                if (mappedGlobalId != null) {
                    mappedLocalPhotoIds.add(localPhotoId)
                }
            }
        }
        return mappedLocalPhotoIds
    }

    private fun purgeLocalPhotoFiles(photo: PhotoEntity?) {
        photo?.photoUri?.let { uriStr ->
            try {
                val f = File(uriStr)
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
        photo?.previewPhotoUri?.let { prevStr ->
            try {
                val f = File(prevStr)
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
        photo?.lowerResolutionPhotoUri?.let { thumbStr ->
            try {
                val f = File(thumbStr)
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
        val defaultDateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val userId = dataStoreManager.userIdFlow.first() ?: "unknown"
        var hasResetOnce = false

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

            appDatabase.withTransaction {
                val pendingClusterThumbnails = mutableMapOf<Long, Long>()

                // 1. Process Clusters
                for (c in clusters) {
                    try {
                        val globalClusterId = c.clusterId
                        val existing = photoDao.getClusterByGlobalClusterId(globalClusterId)

                        if (c.isDeleted) {
                            if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    photoDao.updateClusterRevision(globalClusterId, c.revision)
                                } else {
                                    photoDao.unlinkPhotosFromCluster(existing.localClusterId)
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
                            val resolvedThumbLocalId = c.thumbnailPhotoId?.let { thumbGlobalId ->
                                photoDao.getPhotoByGlobalPhotoId(thumbGlobalId)?.localPhotoId
                            }

                            var shouldResolveThumb = false
                            val localClusterId = if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    photoDao.updateClusterRevision(globalClusterId, c.revision)
                                } else {
                                    photoDao.updateCluster(
                                        existing.copy(
                                            location = clusterLocation,
                                            thumbnailId = resolvedThumbLocalId ?: existing.thumbnailId,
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
                                }
                                existing.localClusterId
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
                            }

                            // Link any local photos that match this globalClusterId
                            photoDao.linkPhotosToLocalCluster(globalClusterId, localClusterId)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error applying cluster delta ${c.clusterId}: ${e.message}", e)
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
                                    filesToPurge.add(existing)
                                    photoDao.purgePhotoById(existing.localPhotoId)
                                }
                            }
                        } else if (p.isEcho) {
                            if (existing != null) {
                                photoDao.updatePhotoRevision(globalPhotoId, p.revision)
                            }
                        } else {
                            val clusterLocalId = p.clusterId?.let { cId ->
                                photoDao.getClusterByGlobalClusterId(cId)?.localClusterId
                            }
                            val visibility = when (p.visibility) {
                                "PUBLIC" -> Visibility.PUBLIC
                                else -> Visibility.PRIVATE
                            }
                            val pulledLocation = p.location?.let {
                                Location(
                                    latitude = it.latitude ?: 0.0,
                                    longitude = it.longitude ?: 0.0,
                                    locationName = it.locationName ?: "Unknown Location",
                                    isEdited = p.isLocationEdited ?: false
                                )
                            }

                            if (existing != null) {
                                if (existing.syncStatus == SyncStatus.PENDING) {
                                    // Preserve pending local edits; only advance server revision
                                    photoDao.updatePhotoRevision(globalPhotoId, p.revision)
                                } else {
                                    // Update existing record, PRESERVE local photoUri/variant paths!
                                    val updated = existing.copy(
                                        photoName = p.name ?: existing.photoName,
                                        globalClusterId = p.clusterId,
                                        clusterId = clusterLocalId,
                                        photoUrl = p.photoUrl ?: existing.photoUrl,
                                        previewPhotoUrl = p.previewUrl ?: existing.previewPhotoUrl,
                                        thumbnailPhotoUrl = p.thumbnailUrl ?: existing.thumbnailPhotoUrl,
                                        takenAt = p.takenAt ?: existing.takenAt,
                                        editedAt = p.editedAt ?: existing.editedAt,
                                        location = pulledLocation,
                                        isLocationEdited = p.isLocationEdited ?: existing.isLocationEdited,
                                        isDateEdited = p.isDateEdited ?: existing.isDateEdited,
                                        originalLatitude = p.originalLatitude,
                                        originalLongitude = p.originalLongitude,
                                        originalLocationName = p.originalLocationName,
                                        originalTakenAt = p.originalTakenAt,
                                        visibility = visibility,
                                        revision = p.revision,
                                        syncStatus = SyncStatus.SYNCED
                                    )
                                    photoDao.updatePhoto(updated)
                                }
                            } else {
                                val downloaded = downloadedByGlobalId[globalPhotoId]
                                if (downloaded == null && !p.photoUrl.isNullOrBlank()) {
                                    continue
                                }
                                val currentDateStr = defaultDateFormatter.format(Date())
                                val safeName = (p.name ?: "photo").replace("[^a-zA-Z0-9._-]".toRegex(), "_")
                                val fallbackPath = File(picturesDir, "PinPic-Pull-$globalPhotoId-$safeName.jpg").absolutePath

                                val newPhoto = PhotoEntity(
                                    globalPhotoId = globalPhotoId,
                                    globalClusterId = p.clusterId,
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
                                    originalLatitude = p.originalLatitude,
                                    originalLongitude = p.originalLongitude,
                                    originalLocationName = p.originalLocationName,
                                    originalTakenAt = p.originalTakenAt,
                                    visibility = visibility,
                                    userId = userId,
                                    revision = p.revision,
                                    localVersion = 0L,
                                    syncStatus = SyncStatus.SYNCED
                                )
                                photoDao.insertPhoto(newPhoto)
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error applying photo delta ${p.photoId}: ${e.message}", e)
                    }
                }

                // 3. Second pass: resolve cluster thumbnailId for photos pulled in the same batch
                for ((globalClusterId, globalThumbId) in pendingClusterThumbnails) {
                    val thumbLocalId = photoDao.getPhotoByGlobalPhotoId(globalThumbId)?.localPhotoId ?: continue
                    val cluster = photoDao.getClusterByGlobalClusterId(globalClusterId) ?: continue
                    if (cluster.syncStatus != SyncStatus.PENDING && cluster.thumbnailId != thumbLocalId) {
                        photoDao.updateCluster(cluster.copy(thumbnailId = thumbLocalId))
                    }
                }
            }

            filesToPurge.forEach { purgeLocalPhotoFiles(it) }
            if (batchHadDownloadFailure) {
                return false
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
        private const val MAX_RETRY_ATTEMPTS = 5
        const val TAG = "SyncWorker"
        const val UNIQUE_WORK_NAME = "PinPicSyncWork"
        private const val NOTIFICATION_ID = 1001
        private const val BATCH_SIZE = 50
    }
}
