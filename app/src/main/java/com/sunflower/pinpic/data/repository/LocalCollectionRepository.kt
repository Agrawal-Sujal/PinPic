package com.sunflower.pinpic.data.repository

import com.sunflower.pinpic.data.local.dao.CollectionDao
import com.sunflower.pinpic.data.local.dao.PhotoDao
import com.sunflower.pinpic.data.local.entity.CollectionEntity
import com.sunflower.pinpic.data.local.entity.CollectionType
import com.sunflower.pinpic.data.mapper.toDomain
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.domain.model.PhotoCollection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalCollectionRepository @Inject constructor(
    private val collectionDao: CollectionDao,
    private val photoDao: PhotoDao
) {
    private val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    fun getAllCollectionsFlow(): Flow<List<PhotoCollection>> {
        return collectionDao.getAllCollectionsFlow().map { entities ->
            entities.map { entity -> hydrate(entity) }
        }
    }

    suspend fun getCollectionById(id: String): PhotoCollection? {
        val entity = collectionDao.getCollectionById(id) ?: return null
        return hydrate(entity)
    }

    suspend fun createCollection(
        type: CollectionType,
        title: String,
        description: String?,
        selectedPhotos: List<Photo>
    ): String {
        val id = UUID.randomUUID().toString()
        val now = isoFormat.format(Date())
        val sortedDates = selectedPhotos.mapNotNull { it.takenAt.takeIf { d -> d.isNotBlank() } }.sorted()
        val entity = CollectionEntity(
            id = id,
            type = type.key,
            title = title.trim().ifBlank { "${type.label} Story" },
            description = description?.trim()?.takeIf { it.isNotBlank() },
            photoIdsCsv = selectedPhotos.joinToString(",") { it.localPhotoId.toString() },
            coverPhotoId = selectedPhotos.firstOrNull()?.localPhotoId,
            startDate = sortedDates.firstOrNull(),
            endDate = sortedDates.lastOrNull(),
            createdAt = now,
            updatedAt = now,
            isDeleted = false
        )
        collectionDao.insertCollection(entity)
        return id
    }

    suspend fun addPhotosToCollection(id: String, photosToAdd: List<Photo>) {
        if (photosToAdd.isEmpty()) return
        val entity = collectionDao.getCollectionById(id) ?: return
        val updatedIds = (entity.parsedPhotoIds() + photosToAdd.map { it.localPhotoId }).distinct()
        val updatedPhotos = if (updatedIds.isNotEmpty()) {
            photoDao.getPhotosByIds(updatedIds).map { it.toDomain() }
        } else {
            emptyList()
        }
        val sortedDates = updatedPhotos.mapNotNull { it.takenAt.takeIf { d -> d.isNotBlank() } }.sorted()
        val coverId = entity.coverPhotoId?.takeIf { it in updatedIds } ?: updatedIds.firstOrNull()
        collectionDao.updateCollection(
            entity.copy(
                photoIdsCsv = updatedIds.joinToString(","),
                coverPhotoId = coverId,
                startDate = sortedDates.firstOrNull(),
                endDate = sortedDates.lastOrNull(),
                updatedAt = isoFormat.format(Date())
            )
        )
    }

    suspend fun removePhotoFromCollection(id: String, localPhotoId: Int) {
        val entity = collectionDao.getCollectionById(id) ?: return
        val updatedIds = entity.parsedPhotoIds().filter { it != localPhotoId }
        val updatedPhotos = if (updatedIds.isNotEmpty()) {
            photoDao.getPhotosByIds(updatedIds).map { it.toDomain() }
        } else {
            emptyList()
        }
        val sortedDates = updatedPhotos.mapNotNull { it.takenAt.takeIf { d -> d.isNotBlank() } }.sorted()
        val coverId = if (entity.coverPhotoId == localPhotoId) {
            updatedIds.firstOrNull()
        } else {
            entity.coverPhotoId?.takeIf { it in updatedIds } ?: updatedIds.firstOrNull()
        }
        collectionDao.updateCollection(
            entity.copy(
                photoIdsCsv = updatedIds.joinToString(","),
                coverPhotoId = coverId,
                startDate = sortedDates.firstOrNull(),
                endDate = sortedDates.lastOrNull(),
                updatedAt = isoFormat.format(Date())
            )
        )
    }

    suspend fun updateCollectionDetails(
        id: String,
        type: CollectionType,
        title: String,
        description: String?,
        coverPhotoId: Int?
    ) {
        val entity = collectionDao.getCollectionById(id) ?: return
        val validIds = entity.parsedPhotoIds()
        val resolvedCoverId = coverPhotoId?.takeIf { it in validIds } ?: entity.coverPhotoId
        collectionDao.updateCollection(
            entity.copy(
                type = type.key,
                title = title.trim().ifBlank { "${type.label} Story" },
                description = description?.trim()?.takeIf { it.isNotBlank() },
                coverPhotoId = resolvedCoverId,
                updatedAt = isoFormat.format(Date())
            )
        )
    }

    suspend fun deleteCollection(id: String) {
        collectionDao.softDeleteCollection(id, isoFormat.format(Date()))
    }

    private suspend fun hydrate(entity: CollectionEntity): PhotoCollection {
        val ids = entity.parsedPhotoIds()
        val photos = if (ids.isNotEmpty()) {
            photoDao.getPhotosByIds(ids).map { it.toDomain() }
                .sortedBy { it.takenAt }
        } else {
            emptyList()
        }
        val cover = entity.coverPhotoId?.let { coverId ->
            photos.firstOrNull { it.localPhotoId == coverId }
        } ?: photos.firstOrNull()

        return PhotoCollection(
            id = entity.id,
            type = CollectionType.fromKey(entity.type),
            title = entity.title,
            description = entity.description,
            photos = photos,
            coverPhoto = cover,
            startDate = entity.startDate,
            endDate = entity.endDate,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt
        )
    }
}
