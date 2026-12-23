package com.sunflower.pinpic.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.sunflower.pinpic.data.local.AppDatabase
import com.sunflower.pinpic.data.local.dao.CollectionDao
import com.sunflower.pinpic.data.local.dao.PhotoDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    private val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE photos ADD COLUMN isDeleted INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE clusters ADD COLUMN isDeleted INTEGER NOT NULL DEFAULT 0")
        }
    }

    private val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE photos ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE clusters ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
        }
    }

    private val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Recreate photos table with Long globalPhotoId, photoUrl, and V5 edit-tracking fields
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS photos_new (
                    localPhotoId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    globalPhotoId INTEGER,
                    clusterId INTEGER,
                    userId TEXT NOT NULL,
                    photoName TEXT NOT NULL,
                    photoUrl TEXT,
                    takenAt TEXT NOT NULL,
                    uploadedAt TEXT,
                    editedAt TEXT NOT NULL,
                    latitude REAL,
                    longitude REAL,
                    locationName TEXT,
                    isEdited INTEGER,
                    isLocationEdited INTEGER NOT NULL DEFAULT 0,
                    isDateEdited INTEGER NOT NULL DEFAULT 0,
                    originalLatitude REAL,
                    originalLongitude REAL,
                    originalLocationName TEXT,
                    originalTakenAt TEXT,
                    visibility TEXT NOT NULL,
                    photoUri TEXT NOT NULL,
                    lowerResolutionPhotoUri TEXT,
                    isDeleted INTEGER NOT NULL DEFAULT 0,
                    revision INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO photos_new (
                    localPhotoId, globalPhotoId, clusterId, userId, photoName, photoUrl,
                    takenAt, uploadedAt, editedAt, latitude, longitude, locationName, isEdited,
                    isLocationEdited, isDateEdited, originalLatitude, originalLongitude,
                    originalLocationName, originalTakenAt, visibility, photoUri,
                    lowerResolutionPhotoUri, isDeleted, revision
                )
                SELECT
                    localPhotoId,
                    CASE WHEN globalPhotoId GLOB '[0-9]*' THEN CAST(globalPhotoId AS INTEGER) ELSE NULL END,
                    clusterId,
                    userId,
                    photoName,
                    NULL,
                    takenAt,
                    uploadedAt,
                    editedAt,
                    latitude,
                    longitude,
                    locationName,
                    isEdited,
                    0,
                    0,
                    NULL,
                    NULL,
                    NULL,
                    NULL,
                    CASE WHEN visibility = 'FRIENDS' THEN 'PRIVATE' ELSE visibility END,
                    photoUri,
                    lowerResolutionPhotoUri,
                    isDeleted,
                    revision
                FROM photos
                """.trimIndent()
            )
            db.execSQL("DROP TABLE photos")
            db.execSQL("ALTER TABLE photos_new RENAME TO photos")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_photos_clusterId ON photos (clusterId)")

            // Recreate clusters table with Long globalClusterId and without friendPhotoCount
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS clusters_new (
                    localClusterId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    globalClusterId INTEGER,
                    latitude REAL,
                    longitude REAL,
                    locationName TEXT,
                    isEdited INTEGER,
                    thumbnailId INTEGER,
                    photoCount INTEGER NOT NULL DEFAULT 0,
                    visibility TEXT NOT NULL,
                    publicPhotoCount INTEGER NOT NULL DEFAULT 0,
                    privatePhotoCount INTEGER NOT NULL DEFAULT 0,
                    isDeleted INTEGER NOT NULL DEFAULT 0,
                    revision INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO clusters_new (
                    localClusterId, globalClusterId, latitude, longitude, locationName, isEdited,
                    thumbnailId, photoCount, visibility, publicPhotoCount, privatePhotoCount,
                    isDeleted, revision
                )
                SELECT
                    localClusterId,
                    CASE WHEN globalClusterId GLOB '[0-9]*' THEN CAST(globalClusterId AS INTEGER) ELSE NULL END,
                    latitude,
                    longitude,
                    locationName,
                    isEdited,
                    thumbnailId,
                    photoCount,
                    CASE WHEN publicPhotoCount > 0 THEN 'PUBLIC' ELSE 'PRIVATE' END,
                    publicPhotoCount,
                    privatePhotoCount + friendPhotoCount,
                    isDeleted,
                    revision
                FROM clusters
                """.trimIndent()
            )
            db.execSQL("DROP TABLE clusters")
            db.execSQL("ALTER TABLE clusters_new RENAME TO clusters")
        }
    }

    private val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS collections (
                    id TEXT PRIMARY KEY NOT NULL,
                    type TEXT NOT NULL,
                    title TEXT NOT NULL,
                    description TEXT,
                    photoIdsCsv TEXT NOT NULL,
                    coverPhotoId INTEGER,
                    startDate TEXT,
                    endDate TEXT,
                    createdAt TEXT NOT NULL,
                    updatedAt TEXT NOT NULL,
                    isDeleted INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
        }
    }

    private val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE photos ADD COLUMN previewPhotoUri TEXT")
            db.execSQL("ALTER TABLE photos ADD COLUMN previewPhotoUrl TEXT")
            db.execSQL("ALTER TABLE photos ADD COLUMN thumbnailPhotoUrl TEXT")
        }
    }

    private val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Add state-based sync columns to photos (mirroring Web db.version(7))
            db.execSQL("ALTER TABLE photos ADD COLUMN globalClusterId INTEGER")
            db.execSQL("ALTER TABLE photos ADD COLUMN clearLocation INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE photos ADD COLUMN clearCluster INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE photos ADD COLUMN localVersion INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE photos ADD COLUMN syncStatus TEXT NOT NULL DEFAULT 'SYNCED'")

            // Add state-based sync columns to clusters
            db.execSQL("ALTER TABLE clusters ADD COLUMN localVersion INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE clusters ADD COLUMN syncStatus TEXT NOT NULL DEFAULT 'SYNCED'")

            // Backfill photos.globalClusterId from linked clusters
            db.execSQL(
                """
                UPDATE photos
                SET globalClusterId = (
                    SELECT clusters.globalClusterId
                    FROM clusters
                    WHERE clusters.localClusterId = photos.clusterId
                )
                WHERE clusterId IS NOT NULL
                """.trimIndent()
            )

            // Migrate any still-PENDING rows from sync_operations before dropping the table
            db.execSQL(
                """
                UPDATE photos
                SET localVersion = CASE WHEN localVersion < 1 THEN 1 ELSE localVersion END,
                    syncStatus = 'PENDING'
                WHERE CAST(localPhotoId AS TEXT) IN (
                    SELECT entityId FROM sync_operations
                    WHERE entityType = 'PHOTOS' AND status = 'PENDING'
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                UPDATE clusters
                SET localVersion = CASE WHEN localVersion < 1 THEN 1 ELSE localVersion END,
                    syncStatus = 'PENDING'
                WHERE CAST(localClusterId AS TEXT) IN (
                    SELECT entityId FROM sync_operations
                    WHERE entityType = 'CLUSTER' AND status = 'PENDING'
                )
                """.trimIndent()
            )

            db.execSQL("DROP TABLE IF EXISTS sync_operations")

            db.execSQL("CREATE INDEX IF NOT EXISTS index_photos_globalPhotoId ON photos (globalPhotoId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_photos_globalClusterId ON photos (globalClusterId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_photos_syncStatus ON photos (syncStatus)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_clusters_globalClusterId ON clusters (globalClusterId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_clusters_syncStatus ON clusters (syncStatus)")
        }
    }

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "pinpic_db"
        )
            .addMigrations(
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13
            )
            .fallbackToDestructiveMigration(true)
            .build()
    }

    @Provides
    @Singleton
    fun providePhotoDao(database: AppDatabase): PhotoDao {
        return database.photoDao()
    }

    @Provides
    @Singleton
    fun provideCollectionDao(database: AppDatabase): CollectionDao {
        return database.collectionDao()
    }
}
