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
import com.sunflower.pinpic.data.local.entity.Visibility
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
import kotlinx.coroutines.flow.combine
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
import java.util.TimeZone
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

private const val REBUILD_INTERVAL_MS = 5_000L

data class CameraState(val bbox: BBox, val zoom: Int)

data class MapUiState(
    val isLoading: Boolean = true,
    val visibleNodes: List<ClusterNode> = emptyList(),
    val errorMessage: String? = null,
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
            combine(
                camera.filterNotNull(),
                mapClusteringSystem.indexVersion
            ) { state, _ -> state }
                .debounce(10.milliseconds)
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

    fun getChildrenForNode(nodeId: Long): List<ClusterNode> {
        return mapClusteringSystem.getChildren(nodeId)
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
            val thumbId = cluster.thumbnail?.localPhotoId?.takeIf { it > 0 }
            val updated = if (thumbId != null) {
                localPhotoRepository.updateClusterThumbnail(cluster.localClusterId, thumbId)
            } else {
                localPhotoRepository.updateCluster(cluster)
            }
            if (updated) {
                mapClusteringSystem.rebuild()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun deletePhotos(photos: List<Photo>) {
        viewModelScope.launch {
            localPhotoRepository.deletePhotos(photos)
            mapClusteringSystem.rebuild()
            camera.value?.let { state ->
                val newNodes = withContext(Dispatchers.Default) { queryForLocked(state) }
                _uiState.update { it.copy(visibleNodes = newNodes) }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun updatePhotosVisibility(photos: List<Photo>, visibility: Visibility) {
        viewModelScope.launch {
            val ok = localPhotoRepository.updatePhotosVisibility(photos, visibility)
            if (ok) {
                mapClusteringSystem.rebuild()
                camera.value?.let { state ->
                    val newNodes = withContext(Dispatchers.Default) { queryForLocked(state) }
                    _uiState.update { it.copy(visibleNodes = newNodes) }
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun editPhotoDetails(
        photo: Photo,
        newName: String,
        newVisibility: Visibility,
        newLocation: Location?,
        newTakenAt: String,
        resetLocation: Boolean,
        resetDate: Boolean,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val ok = localPhotoRepository.editPhotoDetails(
                photo = photo,
                newName = newName,
                newVisibility = newVisibility,
                newLocation = newLocation,
                newTakenAt = newTakenAt,
                resetLocation = resetLocation,
                resetDate = resetDate
            )
            if (ok) {
                mapClusteringSystem.rebuild()
                camera.value?.let { state ->
                    val newNodes = withContext(Dispatchers.Default) { queryForLocked(state) }
                    _uiState.update { it.copy(visibleNodes = newNodes) }
                }
            }
            onComplete?.invoke(ok)
        }
    }

    suspend fun getAllPhotosForPicker(): List<Photo> {
        return withContext(Dispatchers.IO) {
            localPhotoRepository.getAllPhotosSnapshot()
        }
    }

    suspend fun getPhotosOfCluster(clusterId: Int): List<Photo> {
        return withContext(Dispatchers.IO) {
            localPhotoRepository.getPhotosOfCluster(clusterId)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun addExistingPhotosToCluster(
        photos: List<Photo>,
        cluster: Cluster?,
        fallbackLocation: Location?,
        onComplete: ((Int?, List<Photo>) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (photos.isEmpty()) return@launch
            val targetClusterId = if (cluster != null) {
                val ok = localPhotoRepository.addPhotosInCluster(photos, cluster)
                if (ok) cluster.localClusterId else null
            } else if (fallbackLocation != null) {
                val (newId, _) = localPhotoRepository.savePhotosWithNewCluster(
                    photos = photos,
                    location = fallbackLocation
                )
                newId.takeIf { it > 0 }
            } else {
                null
            }

            if (targetClusterId != null) {
                mapClusteringSystem.rebuild()
                camera.value?.let { state ->
                    val newNodes = withContext(Dispatchers.Default) { queryForLocked(state) }
                    _uiState.update { it.copy(visibleNodes = newNodes) }
                }
                val refreshed = localPhotoRepository.getPhotosOfCluster(targetClusterId)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(targetClusterId, refreshed)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun importPhotosIntoCluster(
        context: Context,
        uris: List<Uri>,
        cluster: Cluster?,
        fallbackLocation: Location,
        onComplete: ((Int?, List<Photo>) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (uris.isEmpty()) return@launch
            val resolver = context.contentResolver
            val filePrefixFormatter = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS", Locale.US)
            val utcIsoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val nowIso = utcIsoFormatter.format(Date())
            val userId = dataStoreManager.userIdFlow.first()
            val picturesDir = (context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir).apply {
                mkdirs()
            }
            val targetLocation = cluster?.location ?: fallbackLocation
            val savedPhotos = mutableListOf<Photo>()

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
                    } else null

                    savedPhotos.add(
                        Photo(
                            userId = userId ?: "unknown",
                            photoName = fileName,
                            takenAt = nowIso,
                            editedAt = nowIso,
                            location = targetLocation,
                            photoUrl = destFile.absolutePath,
                            previewPhotoUrl = variants?.previewPath,
                            lowerResolutionPhotoUrl = variants?.thumbnailPath
                        )
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            if (savedPhotos.isEmpty()) return@launch

            val targetClusterId = if (cluster != null) {
                val ok = localPhotoRepository.addNewPhotosToExistingCluster(savedPhotos, cluster.localClusterId)
                if (ok) cluster.localClusterId else null
            } else {
                val (newId, _) = localPhotoRepository.savePhotosWithNewCluster(
                    photos = savedPhotos,
                    location = targetLocation
                )
                newId.takeIf { it > 0 }
            }

            if (targetClusterId != null) {
                mapClusteringSystem.rebuild()
                camera.value?.let { state ->
                    val newNodes = withContext(Dispatchers.Default) { queryForLocked(state) }
                    _uiState.update { it.copy(visibleNodes = newNodes) }
                }
                val refreshed = localPhotoRepository.getPhotosOfCluster(targetClusterId)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(targetClusterId, refreshed)
                }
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
            if (uris.isEmpty()) return@launch
            val resolver = context.contentResolver
            val filePrefixFormatter = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS", Locale.US)
            val utcIsoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }

            // Convert user-selected local date/time into sortable UTC ISO-8601
            val finalTakenAt = try {
                if (!dateStr.isNullOrBlank()) {
                    val combined = if (!timeStr.isNullOrBlank()) "$dateStr $timeStr" else "$dateStr 12:00 PM"
                    val parsed = listOf(
                        SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.US),
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US),
                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US),
                        SimpleDateFormat("yyyy-MM-dd", Locale.US)
                    ).firstNotNullOfOrNull { fmt ->
                        runCatching { fmt.parse(combined) ?: fmt.parse(dateStr) }.getOrNull()
                    }
                    utcIsoFormatter.format(parsed ?: Date())
                } else {
                    utcIsoFormatter.format(Date())
                }
            } catch (_: Exception) {
                utcIsoFormatter.format(Date())
            }

            val savedPhotos = mutableListOf<Photo>()
            val userId = dataStoreManager.userIdFlow.first()
            val picturesDir = (context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir).apply {
                mkdirs()
            }
            val location = Location(
                latitude = latLng.latitude,
                longitude = latLng.longitude,
                locationName = "Unknown Location",
                isEdited = false
            )

            // Copy files and generate variants BEFORE inserting anything into DB (prevents ghost clusters)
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

                    savedPhotos.add(
                        Photo(
                            userId = userId ?: "unknown",
                            photoName = fileName,
                            takenAt = finalTakenAt,
                            editedAt = utcIsoFormatter.format(Date()),
                            location = location,
                            photoUrl = destFile.absolutePath,
                            previewPhotoUrl = variants?.previewPath,
                            lowerResolutionPhotoUrl = variants?.thumbnailPath
                        )
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // Atomically create cluster + insert/link all photos + trigger sync once
            if (savedPhotos.isNotEmpty()) {
                localPhotoRepository.savePhotosWithNewCluster(
                    photos = savedPhotos,
                    location = location
                )
                mapClusteringSystem.rebuild()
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
