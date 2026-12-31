package com.sunflower.pinpic.common

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.sunflower.pinpic.domain.model.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit

data class SavePhotosResult(
    val savedCount: Int,
    val failedCount: Int
)

object MediaStoreUtils {

    private const val TAG = "MediaStoreUtils"

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private val MIME_TO_EXT = mapOf(
        "image/jpeg" to "jpg",
        "image/jpg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "image/gif" to "gif",
        "image/avif" to "avif",
        "image/bmp" to "bmp",
        "image/tiff" to "tiff",
        "image/x-adobe-dng" to "dng"
    )

    private val EXT_TO_MIME = MIME_TO_EXT.entries.associate { (k, v) -> v to k } + mapOf(
        "jpeg" to "image/jpeg",
        "tif" to "image/tiff"
    )

    private val KNOWN_EXTENSIONS = EXT_TO_MIME.keys

    /**
     * Saves photos to Pictures/PinPic in original quality with preserved extension and metadata.
     * Supports local files, content:// URIs, and remote http(s):// URLs (via photo.remotePhotoUrl or photo.photoUrl).
     */
    suspend fun savePhotosToDevice(
        context: Context,
        photos: List<Photo>,
        onProgress: ((current: Int, total: Int) -> Unit)? = null
    ): SavePhotosResult = withContext(Dispatchers.IO) {
        var saved = 0
        var failed = 0
        val usedNames = mutableSetOf<String>()

        photos.forEachIndexed { index, photo ->
            try {
                val ok = saveSinglePhoto(context, photo, usedNames)
                if (ok) saved++ else failed++
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save photo ${photo.localPhotoId}: ${e.message}", e)
                failed++
            }
            onProgress?.invoke(index + 1, photos.size)
        }

        SavePhotosResult(savedCount = saved, failedCount = failed)
    }

    private fun saveSinglePhoto(
        context: Context,
        photo: Photo,
        usedNames: MutableSet<String>
    ): Boolean {
        val localPath = photo.photoUrl
        val remoteUrl = photo.remotePhotoUrl?.takeIf { it.startsWith("http") }
            ?: localPath.takeIf { it.startsWith("http") }

        // 1. Local file path
        if (!localPath.startsWith("http") && !localPath.startsWith("content://")) {
            val file = File(localPath)
            if (file.exists() && file.length() > 0L) {
                val ext = extractExtension(file.name)
                    ?: extractExtension(photo.photoName)
                    ?: "jpg"
                val mimeType = EXT_TO_MIME[ext] ?: "image/jpeg"
                val displayName = resolveUniqueFilename(photo, ext, usedNames)
                FileInputStream(file).use { input ->
                    return writeStreamToMediaStore(context, displayName, mimeType, input)
                }
            }
        }

        // 2. Content URI
        if (localPath.startsWith("content://")) {
            val uri = Uri.parse(localPath)
            val mimeType = context.contentResolver.getType(uri) ?: "image/jpeg"
            val ext = MIME_TO_EXT[mimeType.lowercase()]
                ?: extractExtension(photo.photoName)
                ?: "jpg"
            val displayName = resolveUniqueFilename(photo, ext, usedNames)
            context.contentResolver.openInputStream(uri)?.use { input ->
                return writeStreamToMediaStore(context, displayName, mimeType, input)
            }
        }

        // 3. Fallback: remote HTTPS URL (e.g., other user's photo or uncached cloud photo)
        if (!remoteUrl.isNullOrBlank()) {
            val request = Request.Builder().url(remoteUrl).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "Remote download failed HTTP ${response.code} for $remoteUrl")
                    return false
                }
                val body = response.body ?: return false
                val contentType = response.header("Content-Type")?.substringBefore(";")?.trim()?.lowercase()
                val ext = contentType?.let { MIME_TO_EXT[it] }
                    ?: extractExtensionFromUrl(remoteUrl)
                    ?: extractExtension(photo.photoName)
                    ?: "jpg"
                val mimeType = contentType?.takeIf { it.startsWith("image/") }
                    ?: EXT_TO_MIME[ext]
                    ?: "image/jpeg"
                val displayName = resolveUniqueFilename(photo, ext, usedNames)
                body.byteStream().use { input ->
                    return writeStreamToMediaStore(context, displayName, mimeType, input)
                }
            }
        }

        Log.w(TAG, "No local file or remote URL available for photo ${photo.localPhotoId}")
        return false
    }

    private fun writeStreamToMediaStore(
        context: Context,
        displayName: String,
        mimeType: String,
        inputStream: InputStream
    ): Boolean {
        val resolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/PinPic")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val uri = resolver.insert(collection, contentValues) ?: return false

        return try {
            val out = resolver.openOutputStream(uri) ?: run {
                resolver.delete(uri, null, null)
                return false
            }
            out.use { outputStream ->
                inputStream.copyTo(outputStream)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, contentValues, null, null)
            }
            true
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun sanitizeFilenameBase(raw: String): String {
        val cleaned = raw
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]+"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return cleaned.ifBlank { "photo" }
    }

    private fun extractExtension(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return null
        val ext = name.substring(dot + 1).lowercase()
        return ext.takeIf { it in KNOWN_EXTENSIONS }
    }

    private fun extractExtensionFromUrl(url: String): String? {
        return try {
            val path = URI(url).path
            extractExtension(path)
        } catch (_: Exception) {
            val clean = url.substringBefore('?').substringBefore('#')
            extractExtension(clean)
        }
    }

    private fun resolveUniqueFilename(
        photo: Photo,
        ext: String,
        usedNames: MutableSet<String>
    ): String {
        val rawName = photo.photoName.ifBlank { "photo_${photo.localPhotoId}" }
        val existingExt = extractExtension(rawName)
        val baseWithoutExt = if (existingExt != null) {
            rawName.substring(0, rawName.length - existingExt.length - 1)
        } else {
            rawName
        }
        val safeBase = sanitizeFilenameBase(baseWithoutExt)
        var candidate = "$safeBase.$ext"
        var counter = 1
        while (usedNames.contains(candidate.lowercase())) {
            candidate = "$safeBase ($counter).$ext"
            counter++
        }
        usedNames.add(candidate.lowercase())
        return candidate
    }
}
