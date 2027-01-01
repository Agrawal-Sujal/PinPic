package com.sunflower.pinpic.domain.usecase

import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.repository.LocalPhotoRepository
import com.sunflower.pinpic.domain.model.Location
import com.sunflower.pinpic.domain.model.Photo
import javax.inject.Inject

class SavePhotosUseCase @Inject constructor(
    private val localPhotoRepository: LocalPhotoRepository
) {
    suspend operator fun invoke(photos: List<Photo>, latitude: Double, longitude: Double): Result<Unit> {
        if (photos.isEmpty()) return Result.Success(Unit)
        val cityName = "Unknown Location"
        val clusterLocation = Location(latitude, longitude, cityName)

        val updatedPhotos = photos.map { photo ->
            if (photo.location?.locationName == null) {
                photo.copy(location = photo.location?.copy(locationName = cityName) ?: clusterLocation)
            } else {
                photo
            }
        }

        localPhotoRepository.savePhotosWithNewCluster(
            photos = updatedPhotos,
            location = clusterLocation
        )
        return Result.Success(Unit)
    }
}
