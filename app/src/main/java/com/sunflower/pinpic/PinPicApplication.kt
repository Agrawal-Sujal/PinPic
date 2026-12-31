package com.sunflower.pinpic

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.google.android.gms.maps.MapsInitializer
import com.sunflower.pinpic.data.local.datastore.DataStoreManager
import com.sunflower.pinpic.domain.map.MapClusteringSystem
import com.sunflower.pinpic.worker.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class PinPicApplication : Application(), Configuration.Provider {
    @Inject
    lateinit var mapClusteringSystem: MapClusteringSystem

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var syncScheduler: SyncScheduler

    @Inject
    lateinit var dataStoreManager: DataStoreManager

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().apply {
            if (::workerFactory.isInitialized) {
                setWorkerFactory(workerFactory)
            }
        }.build()

    override fun onCreate() {
        super.onCreate()
        try {
            MapsInitializer.initialize(applicationContext)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        CoroutineScope(Dispatchers.IO).launch {
            mapClusteringSystem.build()
            val token = dataStoreManager.jwtTokenFlow.firstOrNull()
            if (!token.isNullOrBlank()) {
                syncScheduler.scheduleSync()
            }
        }
    }
}