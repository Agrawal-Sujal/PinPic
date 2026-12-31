package com.sunflower.pinpic.presentation.map


import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.maps.model.LatLng
import com.sunflower.pinpic.common.ImageUtils
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.data.remote.api.LocationApi
import com.sunflower.pinpic.data.remote.dto.LocationSuggestionDto
import com.sunflower.pinpic.data.repository.LocalPhotoRepository
import com.sunflower.pinpic.domain.map.BBox
import com.sunflower.pinpic.domain.map.ClusterNode
import com.sunflower.pinpic.domain.map.MapClusteringSystem
import com.sunflower.pinpic.domain.model.Cluster
import com.sunflower.pinpic.domain.model.Location
import com.sunflower.pinpic.domain.model.Photo
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

private const val REBUILD_INTERVAL_MS = 5_000L

data class CameraState(val bbox: BBox, val zoom: Int)

data class MapUiState(
    val isLoading: Boolean = true,
    val visibleNodes: List<ClusterNode> = emptyList(),
    val errorMessage: String? = null,
    var newNodes: Int = 0,
    val isGeneratingDummies: Boolean = false,
    val clusterRadius: Int = MapClusteringSystem.DEFAULT_CLUSTER_RADIUS
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class MapViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localPhotoRepository: LocalPhotoRepository,
    private val dataStoreManager: DataStoreManager,
    private val mapClusteringSystem: MapClusteringSystem,
    private val locationApi: LocationApi
) : ViewModel() {

    private val camera = MutableStateFlow<CameraState?>(null)
    private val _uiState = MutableStateFlow(MapUiState())
    val uiState: StateFlow<MapUiState> = _uiState

    val themeModeFlow = dataStoreManager.themeModeFlow

    init {

        viewModelScope.launch {
            val savedRadius = MapClusteringSystem.normalizeClusterRadius(
                dataStoreManager.clusterRadiusFlow.first()
            )
            _uiState.update { it.copy(clusterRadius = savedRadius) }
            mapClusteringSystem.build(savedRadius.toDouble())
            _uiState.update { it.copy(isLoading = false) }
        }

        viewModelScope.launch {
            camera
                .filterNotNull()
                .debounce(10.milliseconds)
                .distinctUntilChanged()
                .mapLatest { state -> withContext(Dispatchers.Default) { queryForLocked(state) } }
                .collect { newNodes ->
                    _uiState.update { it.copy(visibleNodes = newNodes) }
                }
        }
    }

    suspend fun searchLocations(query: String): kotlin.Result<List<LocationSuggestionDto>> {
        return try {
            val token = dataStoreManager.jwtTokenFlow.first()
                ?: return kotlin.Result.failure(Exception("Not authenticated"))
            val response = locationApi.searchLocations(
                bearerToken = "Bearer $token",
                query = query,
                limit = 6
            )
            if (response.isSuccessful) {
                kotlin.Result.success(response.body() ?: emptyList())
            } else {
                kotlin.Result.failure(Exception("HTTP ${response.code()}"))
            }
        } catch (e: Exception) {
            kotlin.Result.failure(e)
        }
    }

    fun setClusterRadius(radius: Int) {
        val normalized = MapClusteringSystem.normalizeClusterRadius(radius)
        if (normalized == _uiState.value.clusterRadius) return
        _uiState.update { it.copy(clusterRadius = normalized) }
        viewModelScope.launch {
            dataStoreManager.saveClusterRadius(normalized)
            withContext(Dispatchers.Default) {
                mapClusteringSystem.rebuild(normalized.toDouble())
            }
            camera.value?.let { state ->
                val newNodes = withContext(Dispatchers.Default) { queryForLocked(state) }
                _uiState.update { it.copy(visibleNodes = newNodes) }
            }
        }
    }

    fun onCameraIdle(state: CameraState) {
        camera.value = state
    }


    private fun queryForLocked(state: CameraState): List<ClusterNode> {
        val clusterNodes = mapClusteringSystem.getClusters(state.bbox, state.zoom)
        Log.d("MapViewModel", clusterNodes.toString())
        return clusterNodes
    }

    suspend fun getPhotosForNode(nodeId: Long): List<Photo> {
        val leaves = mapClusteringSystem.getLeaves(nodeId)
        val clusterIds = leaves.mapNotNull { it.pointId?.toIntOrNull() }.distinct()
        if (clusterIds.isEmpty()) return emptyList()
        val photos = mutableListOf<Photo>()
        for (clusterId in clusterIds) {
            photos.addAll(localPhotoRepository.getPhotosOfCluster(clusterId))
        }
        return photos.distinctBy { it.localPhotoId }
    }

    suspend fun getPhotosAndClusterForNode(nodeId: Long): Pair<List<Photo>, Cluster?> {
        val leaves = mapClusteringSystem.getLeaves(nodeId)
        val firstClusterId = leaves.firstNotNullOfOrNull { it.pointId?.toIntOrNull() }
        val cluster = firstClusterId?.let { id ->
            localPhotoRepository.getUnMergedCluster().find { it.localClusterId == id }
        }
        return Pair(getPhotosForNode(nodeId), cluster)
    }


    @RequiresApi(Build.VERSION_CODES.O)
    fun updateCluster(cluster: Cluster) {
        viewModelScope.launch {
            localPhotoRepository.updateCluster(cluster)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun deletePhotos(photos: List<Photo>) {
        viewModelScope.launch {
            localPhotoRepository.deletePhotos(photos)
            mapClusteringSystem.rebuild()
            camera.value?.let { state ->
                val newNodes = queryForLocked(state)
                _uiState.update { it.copy(visibleNodes = newNodes) }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun importPhotos(
        context: Context,
        uris: List<Uri>,
        latLng: LatLng,
        dateStr: String?,
        timeStr: String?
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = context.contentResolver
            val defaultTimeFormatter = SimpleDateFormat("HH:mm:ss", Locale.US)
            val defaultDateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val filePrefixFormatter = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS", Locale.US)
            val now = Date()

            val finalDateStr = dateStr ?: defaultDateFormatter.format(now)
            val finalTimeStr = timeStr ?: defaultTimeFormatter.format(now)
            val finalTakenAt = "$finalDateStr $finalTimeStr"

            // 1. Create a cluster first
            val emptyCluster = Cluster(
                location = Location(
                    latitude = latLng.latitude,
                    longitude = latLng.longitude,
                    locationName = "Imported Cluster"
                )
            )
            val clusterId = localPhotoRepository.saveCluster(emptyCluster)

            val savedPhotos = mutableListOf<Photo>()
            var sumLat = 0.0
            var sumLng = 0.0

            val userId = dataStoreManager.userIdFlow.first()
            val picturesDir = (context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir).apply {
                mkdirs()
            }

            // 2. Iterate through URIs and add photos
            uris.forEachIndexed { index, uri ->
                try {
                    val fileName = "PinPic-Import-${filePrefixFormatter.format(Date())}-$index.jpg"
                    val destFile = File(picturesDir, fileName)

                    val inputStream = resolver.openInputStream(uri) ?: return@forEachIndexed
                    inputStream.use { input ->
                        FileOutputStream(destFile).use { outputStream ->
                            input.copyTo(outputStream)
                        }
                    }

                    val variants = if (destFile.exists()) {
                        ImageUtils.generateVariants(
                            context = context,
                            originalUriString = destFile.absolutePath,
                            photoKey = fileName
                        )
                    } else {
                        null
                    }

                    val location = Location(
                        latitude = latLng.latitude,
                        longitude = latLng.longitude,
                        locationName = "Unknown Location",
                        isEdited = false
                    )

                    val photo = Photo(
                        userId = userId ?: "unknown",
                        photoName = fileName,
                        takenAt = finalTakenAt,
                        editedAt = finalTakenAt,
                        location = location,
                        photoUrl = destFile.absolutePath,
                        previewPhotoUrl = variants?.previewPath,
                        lowerResolutionPhotoUrl = variants?.thumbnailPath
                    )

                    val photoId = localPhotoRepository.savePhoto(photo)
                    val savedPhoto = photo.copy(localPhotoId = photoId)
                    savedPhotos.add(savedPhoto)

                    sumLat += latLng.latitude
                    sumLng += latLng.longitude
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // 3. Update the cluster to include all photos and average lat/lng
            if (savedPhotos.isNotEmpty()) {
                val avgLat = sumLat / savedPhotos.size
                val avgLng = sumLng / savedPhotos.size

                val updatedCluster = emptyCluster.copy(
                    localClusterId = clusterId,
                    location = Location(
                        latitude = avgLat,
                        longitude = avgLng,
                        locationName = "Imported Cluster"
                    ),
                    photos = savedPhotos,
                    thumbnail = savedPhotos.first(),
                    photoCount = savedPhotos.size
                )

                localPhotoRepository.updateCluster(updatedCluster)
                localPhotoRepository.addPhotosInCluster(savedPhotos, updatedCluster)
                mapClusteringSystem.addClusters(listOf(updatedCluster))

                camera.value?.let { state ->
                    val newNodes = queryForLocked(state)
                    _uiState.update { it.copy(visibleNodes = newNodes) }
                }
            }
        }
    }


    @RequiresApi(Build.VERSION_CODES.O)
    fun generateDummyPoints(count: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isGeneratingDummies = true) }
            val timeFormatter = SimpleDateFormat("HH:mm:ss", Locale.US)
            val now = Date()
            val dateStr = "2026-01-01"

            val newClusters = mutableListOf<Cluster>()

            for (i in 0 until count) {
                val lat = kotlin.random.Random.nextDouble(-90.0, 90.0)
                val lng = kotlin.random.Random.nextDouble(-180.0, 180.0)

                val location = Location(
                    latitude = lat,
                    longitude = lng,
                    locationName = "Dummy Location $i"
                )
                val photo = Photo(
                    userId = "dummy_user",
                    photoName = "dummy_$i.jpg",
                    takenAt = dateStr,
                    editedAt = dateStr,
                    location = location,
                    photoUrl = "https://picsum.photos/200"
                )

                val photoId = localPhotoRepository.savePhoto(photo)
                val savedPhoto = photo.copy(localPhotoId = photoId)

                val emptyCluster = Cluster(
                    location = location,
                    photoCount = 1,
                    thumbnail = savedPhoto,
                    photos = listOf(savedPhoto)
                )

                val clusterId = localPhotoRepository.saveCluster(emptyCluster)
                val finalCluster = emptyCluster.copy(localClusterId = clusterId)

                localPhotoRepository.addPhotosInCluster(listOf(savedPhoto), finalCluster)
                newClusters.add(finalCluster)
            }

            mapClusteringSystem.addClusters(newClusters)
            camera.value?.let { state ->
                val newNodes = queryForLocked(state)
                _uiState.update { it.copy(visibleNodes = newNodes) }
            }
            _uiState.update { it.copy(isGeneratingDummies = false) }
        }
    }
}
