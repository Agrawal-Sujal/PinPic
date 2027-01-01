package com.sunflower.pinpic.presentation.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.maps.model.LatLng
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.local.entity.Visibility
import com.sunflower.pinpic.data.remote.dto.UserClusterResponse
import com.sunflower.pinpic.domain.map.ClusterNode
import com.sunflower.pinpic.domain.map.GeoClusterIndex
import com.sunflower.pinpic.domain.model.Cluster
import com.sunflower.pinpic.domain.model.Location
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.domain.repository.UserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

data class OtherUserMapUiState(
    val isLoading: Boolean = true,
    val visibleNodes: List<ClusterNode> = emptyList(),
    val errorMessage: String? = null,
    val initialCameraPosition: LatLng? = null,
    val totalClustersCount: Int = 0,
    val totalPhotosCount: Int = 0
)

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class OtherUserMapViewModel @Inject constructor(
    private val userRepository: UserRepository
) : ViewModel() {

    private val camera = MutableStateFlow<CameraState?>(null)
    private val _uiState = MutableStateFlow(OtherUserMapUiState())
    val uiState: StateFlow<OtherUserMapUiState> = _uiState.asStateFlow()

    private var geoClusterIndex: GeoClusterIndex? = null
    private var allClusters: List<Cluster> = emptyList()
    private val clusterKeyByNodePointId = mutableMapOf<String, Cluster>()

    init {
        viewModelScope.launch {
            camera
                .filterNotNull()
                .debounce(16.milliseconds)
                .distinctUntilChanged()
                .mapLatest { state ->
                    withContext(Dispatchers.Default) {
                        geoClusterIndex?.getClusters(state.bbox, state.zoom) ?: emptyList()
                    }
                }
                .collect { nodes ->
                    _uiState.update { it.copy(visibleNodes = nodes) }
                }
        }
    }

    fun loadUserClusters(userId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val result = userRepository.getUserClusters(userId)) {
                is Result.Success -> {
                    withContext(Dispatchers.Default) {
                        setupClusters(result.data)
                    }
                }

                is Result.Error -> {
                    _uiState.update { it.copy(isLoading = false, errorMessage = result.message) }
                }
            }
        }
    }

    private fun setupClusters(clusterResponses: List<UserClusterResponse>) {
        val keyMap = mutableMapOf<String, Cluster>()
        val domainClusters = clusterResponses.mapIndexedNotNull { idx, dto ->
            val lat = dto.location?.latitude ?: return@mapIndexedNotNull null
            val lon = dto.location.longitude ?: return@mapIndexedNotNull null

            val syntheticClusterId = idx + 1
            val domainPhotos = dto.photos.mapIndexed { pIdx, p ->
                val photoLoc = p.location ?: dto.location
                Photo(
                    localPhotoId = (idx + 1) * 10000 + pIdx + 1,
                    globalPhotoId = p.photoId,
                    clusterId = syntheticClusterId,
                    userId = p.userId.toString(),
                    photoName = p.name ?: "Photo",
                    takenAt = p.takenAt ?: "",
                    editedAt = "",
                    photoUrl = p.photoUrl ?: "",
                    previewPhotoUrl = p.previewUrl,
                    lowerResolutionPhotoUrl = p.thumbnailUrl,
                    remotePhotoUrl = p.photoUrl,
                    remotePreviewPhotoUrl = p.previewUrl,
                    remoteThumbnailPhotoUrl = p.thumbnailUrl,
                    isLocationEdited = p.isLocationEdited ?: false,
                    isDateEdited = p.isDateEdited ?: false,
                    originalLatitude = p.originalLatitude,
                    originalLongitude = p.originalLongitude,
                    originalLocationName = p.originalLocationName,
                    originalTakenAt = p.originalTakenAt,
                    visibility = Visibility.PUBLIC,
                    location = Location(
                        latitude = photoLoc.latitude ?: lat,
                        longitude = photoLoc.longitude ?: lon,
                        locationName = photoLoc.locationName ?: "Unknown Location",
                        isEdited = p.isLocationEdited ?: false
                    )
                )
            }

            if (domainPhotos.isEmpty()) return@mapIndexedNotNull null

            val clusterGlobalId = dto.clusterId.toLongOrNull()
            val cluster = Cluster(
                localClusterId = syntheticClusterId,
                globalClusterId = clusterGlobalId,
                location = Location(
                    latitude = lat,
                    longitude = lon,
                    locationName = dto.location.locationName ?: "Unknown Location",
                    isEdited = false
                ),
                thumbnail = Photo(
                    localPhotoId = 0,
                    userId = dto.userId.toString(),
                    photoName = "Thumbnail",
                    takenAt = "",
                    editedAt = "",
                    photoUrl = dto.thumbnailUrl ?: domainPhotos.first().effectiveThumbnail,
                    lowerResolutionPhotoUrl = dto.thumbnailUrl ?: domainPhotos.first().lowerResolutionPhotoUrl
                ),
                photoCount = domainPhotos.size,
                photos = domainPhotos,
                visibility = Visibility.PUBLIC
            )
            keyMap[syntheticClusterId.toString()] = cluster
            cluster
        }

        allClusters = domainClusters
        clusterKeyByNodePointId.clear()
        clusterKeyByNodePointId.putAll(keyMap)

        if (domainClusters.isNotEmpty()) {
            geoClusterIndex = GeoClusterIndex.build(
                domainClusters,
                minZoom = 0,
                maxZoom = 21,
                radiusPixels = 40.0
            )

            val firstLoc = domainClusters.first().location
            val centerLatLng =
                if (firstLoc != null) LatLng(firstLoc.latitude, firstLoc.longitude) else null

            val totalPhotos = domainClusters.sumOf { it.photoCount }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    initialCameraPosition = centerLatLng,
                    totalClustersCount = domainClusters.size,
                    totalPhotosCount = totalPhotos
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    visibleNodes = emptyList(),
                    totalClustersCount = 0,
                    totalPhotosCount = 0
                )
            }
        }
    }

    fun onCameraIdle(state: CameraState) {
        camera.value = state
    }

    fun getPhotosForNode(nodeId: Long): List<Photo> {
        val index = geoClusterIndex ?: return emptyList()
        val leaves = index.getLeaves(nodeId)
        val photos = mutableListOf<Photo>()
        for (leaf in leaves) {
            val pointId = leaf.pointId
            if (pointId != null) {
                val cluster = clusterKeyByNodePointId[pointId]
                if (cluster != null) {
                    photos.addAll(cluster.photos ?: emptyList())
                }
            }
        }
        return photos.distinctBy { it.globalPhotoId ?: it.localPhotoId.toString() }
    }

    fun getClusterForNode(nodeId: Long): Cluster? {
        val index = geoClusterIndex ?: return null
        val leaves = index.getLeaves(nodeId)
        val firstLeaf = leaves.firstOrNull() ?: return null
        val pointId = firstLeaf.pointId ?: return null
        return clusterKeyByNodePointId[pointId]
    }

    fun getPhotosAndClusterForNode(nodeId: Long): Pair<List<Photo>, Cluster?> {
        return Pair(getPhotosForNode(nodeId), getClusterForNode(nodeId))
    }
}
