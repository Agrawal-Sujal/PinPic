package com.sunflower.pinpic.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_prefs")

@Singleton
class DataStoreManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cryptoManager: CryptoManager
) {
    companion object {
        val JWT_TOKEN = stringPreferencesKey("jwt_token")
        val USERNAME = stringPreferencesKey("username")
        val EMAIL = stringPreferencesKey("email")
        val PICTURE_URL = stringPreferencesKey("picture_url")
        val USER_ID = stringPreferencesKey("user_id")
        val FULL_NAME = stringPreferencesKey("full_name")
        val MOBILE_NUMBER = stringPreferencesKey("mobile_number")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val LAST_SYNCED_OPERATION_ID = longPreferencesKey("last_synced_operation_id")
        val LAST_SYNCED_REVISION = longPreferencesKey("last_synced_revision")
        val CLUSTER_RADIUS = intPreferencesKey("cluster_radius")
    }

    suspend fun saveAuthInfo(
        jwt: String? = null,
        username: String? = null,
        email: String? = null,
        pictureUrl: String? = null,
        userId: String? = null
    ) {
        context.dataStore.edit { prefs ->
            if (jwt != null) prefs[JWT_TOKEN] = cryptoManager.encrypt(jwt)
            if (username != null) prefs[USERNAME] = username
            if (email != null) prefs[EMAIL] = cryptoManager.encrypt(email)
            if (pictureUrl != null) prefs[PICTURE_URL] = pictureUrl
            if (userId != null) prefs[USER_ID] = cryptoManager.encrypt(userId)
        }
    }

    suspend fun updateProfileInfo(
        fullName: String?,
        email: String?,
        mobileNumber: String?,
        pictureUrl: String?
    ) {
        context.dataStore.edit { prefs ->
            if (fullName != null) prefs[FULL_NAME] = cryptoManager.encrypt(fullName)
            if (email != null) prefs[EMAIL] = cryptoManager.encrypt(email)
            if (mobileNumber != null) prefs[MOBILE_NUMBER] = cryptoManager.encrypt(mobileNumber)
            if (pictureUrl != null) prefs[PICTURE_URL] = pictureUrl
        }
    }

    suspend fun clearAuthInfo() {
        context.dataStore.edit { prefs ->
            prefs.remove(JWT_TOKEN)
            prefs.remove(USERNAME)
            prefs.remove(EMAIL)
            prefs.remove(PICTURE_URL)
            prefs.remove(FULL_NAME)
            prefs.remove(MOBILE_NUMBER)
            prefs.remove(USER_ID)
            prefs.remove(DEVICE_ID)
            prefs.remove(LAST_SYNCED_OPERATION_ID)
            prefs.remove(LAST_SYNCED_REVISION)
        }
    }

    val jwtTokenFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        cryptoManager.decrypt(prefs[JWT_TOKEN])
    }

    val usernameFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[USERNAME]
    }

    val emailFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        cryptoManager.decrypt(prefs[EMAIL])
    }

    val pictureUrlFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[PICTURE_URL]
    }

    val userIdFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        cryptoManager.decrypt(prefs[USER_ID])
    }

    val fullNameFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        cryptoManager.decrypt(prefs[FULL_NAME])
    }

    val mobileNumberFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        cryptoManager.decrypt(prefs[MOBILE_NUMBER])
    }

    val themeModeFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[THEME_MODE]
    }

    suspend fun saveThemeMode(mode: String) {
        context.dataStore.edit { prefs ->
            prefs[THEME_MODE] = mode
        }
    }

    val deviceIdFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        cryptoManager.decrypt(prefs[DEVICE_ID])
    }

    suspend fun saveDeviceId(deviceId: String) {
        context.dataStore.edit { prefs ->
            prefs[DEVICE_ID] = cryptoManager.encrypt(deviceId)
        }
    }

    val lastSyncedOperationIdFlow: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[LAST_SYNCED_OPERATION_ID] ?: 0L
    }

    suspend fun saveLastSyncedOperationId(operationId: Long) {
        context.dataStore.edit { prefs ->
            prefs[LAST_SYNCED_OPERATION_ID] = operationId
        }
    }

    val lastSyncedRevisionFlow: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[LAST_SYNCED_REVISION] ?: 0L
    }

    suspend fun saveLastSyncedRevision(revision: Long) {
        context.dataStore.edit { prefs ->
            prefs[LAST_SYNCED_REVISION] = revision
        }
    }

    val clusterRadiusFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        prefs[CLUSTER_RADIUS] ?: 40
    }

    suspend fun saveClusterRadius(radius: Int) {
        context.dataStore.edit { prefs ->
            prefs[CLUSTER_RADIUS] = radius
        }
    }
}
