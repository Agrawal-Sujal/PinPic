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
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.sunflower.pinpic.common.ImageUtils
import com.sunflower.pinpic.data.local.dao.PhotoDao
import com.sunflower.pinpic.data.local.dao.SyncOperationDao
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.data.local.entity.ClusterEntity
import com.sunflower.pinpic.data.local.entity.EntityType
import com.sunflower.pinpic.data.local.entity.Location
import com.sunflower.pinpic.data.local.entity.Operations
import com.sunflower.pinpic.data.local.entity.PhotoEntity
import com.sunflower.pinpic.data.local.entity.Status
import com.sunflower.pinpic.data.local.entity.SyncOperationEntity
import com.sunflower.pinpic.data.local.entity.Visibility
import com.sunflower.pinpic.data.remote.ImageDownloader
import com.sunflower.pinpic.data.remote.ImageUploader
import com.sunflower.pinpic.data.remote.api.PhotoApi
import com.sunflower.pinpic.data.remote.api.SyncApi
import com.sunflower.pinpic.data.remote.dto.ClusterSyncDto
import com.sunflower.pinpic.data.remote.dto.InitiateUploadRequest
import com.sunflower.pinpic.data.remote.dto.LocationSyncDto
import com.sunflower.pinpic.data.remote.dto.PhotoSyncDto
import com.sunflower.pinpic.data.remote.dto.SyncPushRequest
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncOperationDao: SyncOperationDao,
    private val photoDao: PhotoDao,
    private val syncApi: SyncApi,
    private val photoApi: PhotoApi,
    private val imageUploader: ImageUploader,
    private val imageDownloader: ImageDownloader,
    private val dataStoreManager: DataStoreManager
) : CoroutineWorker(appContext, workerParams) {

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

        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    override suspend fun doWork(): Result {
        Log.i(TAG, "Starting immediate background sync operation...")
        return try {
            val token = dataStoreManager.jwtTokenFlow.first()
            if (token.isNullOrBlank()) {
                Log.w(TAG, "Sync deferred: No auth token found in DataStore. Please log in first.")
                return Result.success()
            }
            val authHeader = "Bearer $token"
            val deviceId = dataStoreManager.deviceIdFlow.first() ?: ""

            // 1. Push Phase: staged push with server-generated ID mapping reconciliation
            val newlyMappedPhotoIds = mutableSetOf<Int>()
            val batchSize = 50
            while (true) {
                val pendingBatch = syncOperationDao.getPendingOperationsBatch(batchSize)
                if (pendingBatch.isEmpty()) {
                    Log.i(TAG, "All pending push operations have been processed.")
                    break
                }
                Log.d(TAG, "Fetched batch of ${pendingBatch.size} pending operations.")

                val clusterUpsertOps = mutableListOf<Pair<SyncOperationEntity, Int>>()
                val photoUpsertOps = mutableListOf<Pair<SyncOperationEntity, Int>>()
                val photoDeleteOps = mutableListOf<Pair<SyncOperationEntity, Int>>()
                val clusterDeleteOps = mutableListOf<Pair<SyncOperationEntity, Int>>()
                var handledAnyLocally = false

                for (op in pendingBatch) {
                    val localId = op.entityId.toIntOrNull()
                    if (localId == null) {
                        Log.w(TAG, "Invalid local entity ID in sync operation: ${op.entityId}, skipping.")
                        syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                        handledAnyLocally = true
                        continue
                    }

                    when (op.entityType) {
                        EntityType.CLUSTER -> when (op.operation) {
                            Operations.ADD, Operations.UPDATE -> clusterUpsertOps.add(op to localId)
                            Operations.DELETE -> clusterDeleteOps.add(op to localId)
                        }
                        EntityType.PHOTOS -> when (op.operation) {
                            Operations.ADD, Operations.UPDATE -> photoUpsertOps.add(op to localId)
                            Operations.DELETE -> photoDeleteOps.add(op to localId)
                        }
                    }
                }

                var pushedSomething = false

                // Stage 1: Cluster Upserts
                if (clusterUpsertOps.isNotEmpty()) {
                    val clustersToSend = mutableListOf<ClusterSyncDto>()
                    val opsToComplete = mutableListOf<SyncOperationEntity>()

                    for ((op, localId) in clusterUpsertOps) {
                        val cluster = photoDao.getClusterById(localId)
                        if (cluster == null || cluster.isDeleted) {
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                            handledAnyLocally = true
                            continue
                        }

                        val thumbnailGlobalPhotoId = cluster.thumbnailId?.let { thumbId ->
                            photoDao.getPhotoById(thumbId)?.globalPhotoId
                        }

                        clustersToSend.add(
                            ClusterSyncDto(
                                localId = localId.toString(),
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
                        opsToComplete.add(op)
                    }

                    if (clustersToSend.isNotEmpty()) {
                        val pushResponse = syncApi.pushMutations(
                            authHeader,
                            SyncPushRequest(deviceId = deviceId, clusters = clustersToSend)
                        )
                        if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                            Log.e(TAG, "Cluster upsert push failed: HTTP ${pushResponse.code()}")
                            return Result.retry()
                        }

                        // Apply server-assigned global cluster IDs
                        for (mapping in pushResponse.body()!!.clusterIdMappings) {
                            val localClusterId = mapping.localId?.toIntOrNull()
                            val globalClusterId = mapping.globalId
                            if (localClusterId != null && globalClusterId != null) {
                                photoDao.updateClusterGlobalId(localClusterId, globalClusterId)
                            }
                        }
                        for (op in opsToComplete) {
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                        }
                        pushedSomething = true
                    }
                }

                // Stage 2: Photo Upserts (upload binary first if missing photoUrl)
                if (photoUpsertOps.isNotEmpty()) {
                    val photosToSend = mutableListOf<PhotoSyncDto>()
                    val opsToComplete = mutableListOf<SyncOperationEntity>()

                    for ((op, localId) in photoUpsertOps) {
                        val photo = photoDao.getPhotoById(localId)
                        if (photo == null || photo.isDeleted) {
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                            handledAnyLocally = true
                            continue
                        }

                        var photoUrl = photo.photoUrl
                        var previewPhotoUrl = photo.previewPhotoUrl
                        var thumbnailPhotoUrl = photo.thumbnailPhotoUrl
                        var previewUri = photo.previewPhotoUri
                        var thumbnailUri = photo.lowerResolutionPhotoUri
                        var previewSize: Long? = previewUri?.let { File(it).takeIf(File::exists)?.length() }
                        var thumbnailSize: Long? = thumbnailUri?.let { File(it).takeIf(File::exists)?.length() }
                        val originalSize: Long? = File(photo.photoUri).takeIf(File::exists)?.length()

                        // Ensure local compressed variants exist before uploading
                        if (previewUri.isNullOrBlank() || thumbnailUri.isNullOrBlank() ||
                            !File(previewUri).exists() || !File(thumbnailUri).exists()
                        ) {
                            val generated = ImageUtils.generateVariants(
                                context = applicationContext,
                                originalUriString = photo.photoUri,
                                photoKey = "${localId}_${photo.photoUri.hashCode()}"
                            )
                            if (generated != null) {
                                previewUri = generated.previewPath
                                thumbnailUri = generated.thumbnailPath
                                previewSize = generated.previewSizeBytes
                                thumbnailSize = generated.thumbnailSizeBytes
                                photoDao.updateVariantUris(localId, previewUri, thumbnailUri)
                            }
                        }

                        if (photoUrl.isNullOrBlank()) {
                            try {
                                Log.d(TAG, "Initiating S3 upload for photo localId=$localId, name=${photo.photoName}")
                                val initResponse = photoApi.initiateUpload(
                                    authHeader,
                                    InitiateUploadRequest(name = photo.photoName)
                                )
                                if (!initResponse.isSuccessful || initResponse.body() == null) {
                                    Log.e(TAG, "Failed to initiate upload for photo $localId: HTTP ${initResponse.code()}")
                                    continue
                                }

                                val uploadInfo = initResponse.body()!!
                                val uploaded = imageUploader.uploadPhotoToPresignedUrl(
                                    uploadInfo.presignedUrl,
                                    Uri.parse(photo.photoUri)
                                )
                                if (!uploaded) {
                                    Log.e(TAG, "Failed to upload image bytes to S3 for photo $localId")
                                    continue
                                }

                                if (!uploadInfo.previewPresignedUrl.isNullOrBlank() && !previewUri.isNullOrBlank()) {
                                    val previewUploaded = imageUploader.uploadPhotoToPresignedUrl(
                                        uploadInfo.previewPresignedUrl,
                                        Uri.fromFile(File(previewUri)),
                                        overrideMimeType = "image/webp"
                                    )
                                    if (previewUploaded) {
                                        previewPhotoUrl = uploadInfo.previewUrl
                                    } else {
                                        Log.w(TAG, "Failed to upload preview variant for photo $localId")
                                    }
                                }

                                if (!uploadInfo.thumbnailPresignedUrl.isNullOrBlank() && !thumbnailUri.isNullOrBlank()) {
                                    val thumbUploaded = imageUploader.uploadPhotoToPresignedUrl(
                                        uploadInfo.thumbnailPresignedUrl,
                                        Uri.fromFile(File(thumbnailUri)),
                                        overrideMimeType = "image/webp"
                                    )
                                    if (thumbUploaded) {
                                        thumbnailPhotoUrl = uploadInfo.thumbnailUrl
                                    } else {
                                        Log.w(TAG, "Failed to upload thumbnail variant for photo $localId")
                                    }
                                }

                                photoUrl = uploadInfo.photoUrl
                                photoDao.updateRemoteVariantUrls(
                                    photo.localPhotoId,
                                    photoUrl,
                                    previewPhotoUrl,
                                    thumbnailPhotoUrl
                                )
                                Log.d(TAG, "S3 upload successful for photo $localId, photoUrl=$photoUrl")
                            } catch (e: Exception) {
                                Log.e(TAG, "Error during S3 upload for photo $localId", e)
                                continue
                            }
                        }

                        val clusterGlobalId = photo.clusterId?.let { clusterLocalId ->
                            photoDao.getClusterById(clusterLocalId)?.globalClusterId
                        }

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
                                clearLocation = photo.location == null && photo.isLocationEdited,
                                clearCluster = photo.clusterId == null,
                                visibility = photo.visibility.name,
                                size = originalSize,
                                previewSize = previewSize,
                                thumbnailSize = thumbnailSize,
                                isDeleted = false
                            )
                        )
                        opsToComplete.add(op)
                    }

                    if (photosToSend.isNotEmpty()) {
                        val pushResponse = syncApi.pushMutations(
                            authHeader,
                            SyncPushRequest(deviceId = deviceId, photos = photosToSend)
                        )
                        if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                            Log.e(TAG, "Photo upsert push failed: HTTP ${pushResponse.code()}")
                            return Result.retry()
                        }

                        for (mapping in pushResponse.body()!!.photoIdMappings) {
                            val localPhotoId = mapping.localId?.toIntOrNull()
                            val globalPhotoId = mapping.globalId
                            if (localPhotoId != null && globalPhotoId != null) {
                                photoDao.updatePhotoGlobalId(localPhotoId, globalPhotoId)
                                newlyMappedPhotoIds.add(localPhotoId)
                            }
                        }
                        for (op in opsToComplete) {
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                        }
                        pushedSomething = true
                    }
                }

                // Follow-up: Update cluster thumbnailPhotoGlobalId for newly mapped photos
                if (newlyMappedPhotoIds.isNotEmpty()) {
                    val allClusters = photoDao.getAllClusters()
                    val thumbUpdates = allClusters.mapNotNull { cluster ->
                        val globalClusterId = cluster.globalClusterId ?: return@mapNotNull null
                        val thumbLocalId = cluster.thumbnailId ?: return@mapNotNull null
                        if (thumbLocalId !in newlyMappedPhotoIds) return@mapNotNull null
                        val thumbGlobalId = photoDao.getPhotoById(thumbLocalId)?.globalPhotoId ?: return@mapNotNull null
                        ClusterSyncDto(
                            localId = cluster.localClusterId.toString(),
                            globalClusterId = globalClusterId,
                            thumbnailPhotoGlobalId = thumbGlobalId,
                            isDeleted = false
                        )
                    }
                    if (thumbUpdates.isNotEmpty()) {
                        val thumbResponse = syncApi.pushMutations(
                            authHeader,
                            SyncPushRequest(deviceId = deviceId, clusters = thumbUpdates)
                        )
                        if (!thumbResponse.isSuccessful) {
                            Log.w(TAG, "Cluster thumbnail follow-up push failed: HTTP ${thumbResponse.code()}")
                        }
                    }
                    newlyMappedPhotoIds.clear()
                }

                // Stage 3: Photo Deletes
                if (photoDeleteOps.isNotEmpty()) {
                    val photosToDelete = mutableListOf<PhotoSyncDto>()
                    val opsToPurge = mutableListOf<Pair<SyncOperationEntity, Int>>()

                    for ((op, localId) in photoDeleteOps) {
                        val photo = photoDao.getPhotoById(localId)
                        val globalPhotoId = photo?.globalPhotoId
                        if (globalPhotoId == null) {
                            purgeLocalPhotoFiles(photo)
                            photoDao.purgePhotoById(localId)
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                            handledAnyLocally = true
                            continue
                        }

                        photosToDelete.add(
                            PhotoSyncDto(
                                localId = localId.toString(),
                                globalPhotoId = globalPhotoId,
                                isDeleted = true
                            )
                        )
                        opsToPurge.add(op to localId)
                    }

                    if (photosToDelete.isNotEmpty()) {
                        val pushResponse = syncApi.pushMutations(
                            authHeader,
                            SyncPushRequest(deviceId = deviceId, photos = photosToDelete)
                        )
                        if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                            Log.e(TAG, "Photo delete push failed: HTTP ${pushResponse.code()}")
                            return Result.retry()
                        }
                        for ((op, localId) in opsToPurge) {
                            purgeLocalPhotoFiles(photoDao.getPhotoById(localId))
                            photoDao.purgePhotoById(localId)
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                        }
                        pushedSomething = true
                    }
                }

                // Stage 4: Cluster Deletes
                if (clusterDeleteOps.isNotEmpty()) {
                    val clustersToDelete = mutableListOf<ClusterSyncDto>()
                    val opsToPurge = mutableListOf<Pair<SyncOperationEntity, Int>>()

                    for ((op, localId) in clusterDeleteOps) {
                        val cluster = photoDao.getClusterById(localId)
                        val globalClusterId = cluster?.globalClusterId
                        if (globalClusterId == null) {
                            photoDao.purgeClusterById(localId)
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                            handledAnyLocally = true
                            continue
                        }

                        clustersToDelete.add(
                            ClusterSyncDto(
                                localId = localId.toString(),
                                globalClusterId = globalClusterId,
                                isDeleted = true
                            )
                        )
                        opsToPurge.add(op to localId)
                    }

                    if (clustersToDelete.isNotEmpty()) {
                        val pushResponse = syncApi.pushMutations(
                            authHeader,
                            SyncPushRequest(deviceId = deviceId, clusters = clustersToDelete)
                        )
                        if (!pushResponse.isSuccessful || pushResponse.body() == null) {
                            Log.e(TAG, "Cluster delete push failed: HTTP ${pushResponse.code()}")
                            return Result.retry()
                        }
                        for ((op, localId) in opsToPurge) {
                            photoDao.purgeClusterById(localId)
                            syncOperationDao.updateStatus(op.operationId, Status.COMPLETED)
                        }
                        pushedSomething = true
                    }
                }

                if (!pushedSomething && !handledAnyLocally) {
                    Log.w(TAG, "No items in the current batch could be prepared. Will retry later.")
                    return Result.retry()
                }
            }

            // 2. Pull Phase: pull changes made by other devices from the cloud
            Log.i(TAG, "Push phase completed. Starting pull sync phase...")
            pullDeltasFromCloud(authHeader, deviceId)

            Log.i(TAG, "Sync operation finished successfully.")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Error executing sync operation: ${e.message}", e)
            Result.retry()
        }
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

    private suspend fun pullDeltasFromCloud(authHeader: String, deviceId: String) {
        val pullBatchSize = 100
        val picturesDir = (applicationContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            ?: applicationContext.filesDir).apply { mkdirs() }
        val defaultDateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val userId = dataStoreManager.userIdFlow.first() ?: "unknown"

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
            } catch (e: Exception) {
                Log.e(TAG, "Delta pull request failed: ${e.message}", e)
                break
            }

            if (!pullResponse.isSuccessful || pullResponse.body() == null) {
                Log.e(TAG, "Delta pull returned HTTP ${pullResponse.code()}")
                break
            }

            val body = pullResponse.body()!!
            if (body.resetRequired) {
                Log.w(TAG, "Server requested sync reset. Resetting local cursor...")
                dataStoreManager.saveLastSyncedRevision(0L)
                return
            }

            val clusters = body.clusters
            val photos = body.photos

            if (clusters.isEmpty() && photos.isEmpty()) {
                Log.i(TAG, "No new deltas from cloud.")
                break
            }

            Log.i(TAG, "Applying ${clusters.size} cluster deltas and ${photos.size} photo deltas.")

            // 1. Process Clusters
            for (c in clusters) {
                try {
                    val globalClusterId = c.clusterId
                    val existing = photoDao.getClusterByGlobalClusterId(globalClusterId)

                    if (c.isDeleted) {
                        if (existing != null) {
                            photoDao.purgeClusterById(existing.localClusterId)
                        }
                    } else if (c.isEcho) {
                        photoDao.updateClusterRevision(globalClusterId, c.revision)
                    } else {
                        val visibility = when (c.visibility) {
                            "PUBLIC" -> Visibility.PUBLIC
                            else -> Visibility.PRIVATE
                        }
                        val clusterData = ClusterEntity(
                            localClusterId = existing?.localClusterId ?: 0,
                            globalClusterId = globalClusterId,
                            location = c.location?.let {
                                Location(
                                    latitude = it.latitude ?: 0.0,
                                    longitude = it.longitude ?: 0.0,
                                    locationName = it.locationName ?: "Unknown Location",
                                    isEdited = false
                                )
                            },
                            thumbnailId = existing?.thumbnailId,
                            photoCount = c.photoCount ?: 0,
                            visibility = visibility,
                            publicPhotoCount = c.publicPhotoCount ?: 0,
                            privatePhotoCount = c.privatePhotoCount ?: 0,
                            revision = c.revision,
                            isDeleted = false
                        )
                        if (existing != null) {
                            photoDao.updateClusters(listOf(clusterData))
                        } else {
                            photoDao.insertCluster(clusterData)
                        }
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
                            purgeLocalPhotoFiles(existing)
                            photoDao.purgePhotoById(existing.localPhotoId)
                        }
                    } else if (p.isEcho) {
                        photoDao.updatePhotoRevision(globalPhotoId, p.revision)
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
                            // Update existing record, PRESERVE local photoUri!
                            val updated = existing.copy(
                                photoName = p.name ?: existing.photoName,
                                clusterId = clusterLocalId ?: existing.clusterId,
                                photoUrl = p.photoUrl ?: existing.photoUrl,
                                previewPhotoUrl = p.previewUrl ?: existing.previewPhotoUrl,
                                thumbnailPhotoUrl = p.thumbnailUrl ?: existing.thumbnailPhotoUrl,
                                takenAt = p.takenAt ?: existing.takenAt,
                                editedAt = p.editedAt ?: existing.editedAt,
                                location = pulledLocation ?: existing.location,
                                isLocationEdited = p.isLocationEdited ?: existing.isLocationEdited,
                                isDateEdited = p.isDateEdited ?: existing.isDateEdited,
                                originalLatitude = p.originalLatitude ?: existing.originalLatitude,
                                originalLongitude = p.originalLongitude ?: existing.originalLongitude,
                                originalLocationName = p.originalLocationName ?: existing.originalLocationName,
                                originalTakenAt = p.originalTakenAt ?: existing.originalTakenAt,
                                visibility = visibility,
                                revision = p.revision
                            )
                            photoDao.updatePhoto(updated)
                        } else {
                            // New photo from another device: download all 3 variants from S3
                            val safeName = (p.name ?: "photo").replace("[^a-zA-Z0-9._-]".toRegex(), "_")
                            val fileName = "PinPic-Pull-$globalPhotoId-$safeName.jpg"
                            val destFile = File(picturesDir, fileName)

                            val previewsDir = File(applicationContext.filesDir, "previews").apply { mkdirs() }
                            val thumbnailsDir = File(applicationContext.filesDir, "thumbnails").apply { mkdirs() }
                            val previewFile = File(previewsDir, "prev_pull_${globalPhotoId}.webp")
                            val thumbnailFile = File(thumbnailsDir, "thumb_pull_${globalPhotoId}.webp")

                            p.photoUrl?.let { url ->
                                imageDownloader.downloadPhotoToFile(url, destFile)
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

                            // If remote variants were missing (legacy photo), generate locally from original
                            if ((localPreviewPath == null || localThumbnailPath == null) && destFile.exists()) {
                                try {
                                    val generated = ImageUtils.generateVariants(
                                        context = applicationContext,
                                        originalUriString = destFile.absolutePath,
                                        photoKey = "pull_${globalPhotoId}"
                                    )
                                    if (generated != null) {
                                        if (localPreviewPath == null) localPreviewPath = generated.previewPath
                                        if (localThumbnailPath == null) localThumbnailPath = generated.thumbnailPath
                                    }
                                } catch (_: Exception) {}
                            }

                            val currentDateStr = defaultDateFormatter.format(Date())
                            val newPhoto = PhotoEntity(
                                globalPhotoId = globalPhotoId,
                                photoName = p.name ?: "Untitled",
                                photoUri = destFile.absolutePath,
                                previewPhotoUri = localPreviewPath,
                                lowerResolutionPhotoUri = localThumbnailPath,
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
                                clusterId = clusterLocalId,
                                revision = p.revision
                            )

                            photoDao.insertPhoto(newPhoto)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error applying photo delta ${p.photoId}: ${e.message}", e)
                }
            }

            dataStoreManager.saveLastSyncedRevision(body.nextCursor)

            if (!body.hasMore) {
                break
            }
        }
    }

    companion object {
        const val TAG = "SyncWorker"
        const val UNIQUE_WORK_NAME = "PinPicSyncWork"
        private const val NOTIFICATION_ID = 1001
    }
}
