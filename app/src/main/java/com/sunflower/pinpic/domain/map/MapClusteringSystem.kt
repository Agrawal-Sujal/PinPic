package com.sunflower.pinpic.domain.map

import android.util.Log
import com.sunflower.pinpic.data.repository.LocalPhotoRepository
import com.sunflower.pinpic.domain.model.Cluster
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class MapClusteringSystem @Inject constructor(
    private val localPhotoRepository: LocalPhotoRepository
) {
    private val buildMutex = Mutex()
    @Volatile
    private var index: GeoClusterIndex? = null
    @Volatile
    private var currentRadiusPixels: Double = DEFAULT_CLUSTER_RADIUS.toDouble()

    companion object {
        const val DEFAULT_CLUSTER_RADIUS = 40
        val CLUSTER_RADIUS_POINTS = listOf(10, 25, 40, 55, 70, 85, 100)
        val MIN_CLUSTER_RADIUS = CLUSTER_RADIUS_POINTS.first()
        val MAX_CLUSTER_RADIUS = CLUSTER_RADIUS_POINTS.last()
        const val CLUSTER_RADIUS_STEP = 15

        fun normalizeClusterRadius(value: Int?): Int {
            if (value == null) return DEFAULT_CLUSTER_RADIUS
            return CLUSTER_RADIUS_POINTS.minByOrNull { abs(it - value) } ?: DEFAULT_CLUSTER_RADIUS
        }
    }

    suspend fun build(radiusPixels: Double = currentRadiusPixels) {
        buildMutex.withLock {
            val normalized = normalizeClusterRadius(radiusPixels.toInt()).toDouble()
            currentRadiusPixels = normalized
            Log.d("MapClusteringSystem", "Build started with radiusPixels=$normalized")
            val clusters = localPhotoRepository.getUnMergedCluster()
            index = GeoClusterIndex.build(clusters, minZoom = 0, maxZoom = 21, radiusPixels = normalized)
            Log.d("MapClusteringSystem", "Build ended")
        }
    }

    suspend fun rebuild(radiusPixels: Double = currentRadiusPixels) {
        build(radiusPixels)
    }

    suspend fun addClusters(clusters: List<Cluster>) {
        rebuild()
    }

    fun getClusters(bbox: BBox, zoom: Int): List<ClusterNode> {
        return index?.getClusters(bbox, zoom) ?: emptyList()
    }

    fun getLeaves(nodeId: Long): List<ClusterNode> {
        return index?.getLeaves(nodeId) ?: emptyList()
    }

    fun clear() {
        index = null
    }
}
