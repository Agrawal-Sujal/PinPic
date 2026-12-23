package com.sunflower.pinpic.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class GeneratedImageVariants(
    val previewPath: String,
    val thumbnailPath: String,
    val previewSizeBytes: Long,
    val thumbnailSizeBytes: Long
)

object ImageUtils {

    const val PREVIEW_MAX_DIMENSION = 1080
    const val PREVIEW_QUALITY = 80
    const val THUMBNAIL_MAX_DIMENSION = 256
    const val THUMBNAIL_QUALITY = 75

    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

    private fun openStream(context: Context, uriString: String): InputStream? {
        return try {
            when {
                uriString.startsWith("content://") || uriString.startsWith("file://") ->
                    context.contentResolver.openInputStream(Uri.parse(uriString))
                uriString.startsWith("/") -> {
                    val file = File(uriString)
                    if (file.exists()) file.inputStream() else null
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readExifOrientation(context: Context, uriString: String): Int {
        return try {
            when {
                uriString.startsWith("content://") || uriString.startsWith("file://") -> {
                    context.contentResolver.openInputStream(Uri.parse(uriString))?.use { stream ->
                        ExifInterface(stream).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                }
                uriString.startsWith("/") -> {
                    ExifInterface(uriString).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }
                else -> ExifInterface.ORIENTATION_NORMAL
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun orientationMatrix(orientation: Int): Matrix {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
        }
        return matrix
    }

    private fun scaleDownToMax(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val largestSide = max(bitmap.width, bitmap.height)
        if (largestSide <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / largestSide.toFloat()
        val targetW = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    /**
     * Generates both compressed variants in a single chained pass:
     *   Original -> Preview (<=1080px WebP q80) -> Thumbnail (<=256px WebP q75)
     *
     * Never upscales images smaller than the target dimensions.
     */
    suspend fun generateVariants(
        context: Context,
        originalUriString: String,
        photoKey: String? = null
    ): GeneratedImageVariants? = withContext(Dispatchers.IO) {
        val previewDir = File(context.filesDir, "previews").apply { mkdirs() }
        val thumbnailDir = File(context.filesDir, "thumbnails").apply { mkdirs() }

        val key = (photoKey ?: "${System.currentTimeMillis()}_${originalUriString.hashCode()}")
            .replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        val previewFile = File(previewDir, "prev_${key}.webp")
        val thumbnailFile = File(thumbnailDir, "thumb_${key}.webp")

        if (previewFile.exists() && previewFile.length() > 0L &&
            thumbnailFile.exists() && thumbnailFile.length() > 0L
        ) {
            return@withContext GeneratedImageVariants(
                previewPath = previewFile.absolutePath,
                thumbnailPath = thumbnailFile.absolutePath,
                previewSizeBytes = previewFile.length(),
                thumbnailSizeBytes = thumbnailFile.length()
            )
        }

        var decoded: Bitmap? = null
        var oriented: Bitmap? = null
        var previewBmp: Bitmap? = null
        var thumbBmp: Bitmap? = null

        try {
            // 1. Decode image bounds to compute power-of-2 inSampleSize
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream(context, originalUriString)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOptions)
            } ?: return@withContext null

            if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
                return@withContext null
            }

            var inSampleSize = 1
            val halfH = boundsOptions.outHeight / 2
            val halfW = boundsOptions.outWidth / 2
            while (
                halfH / inSampleSize >= PREVIEW_MAX_DIMENSION &&
                halfW / inSampleSize >= PREVIEW_MAX_DIMENSION
            ) {
                inSampleSize *= 2
            }

            // 2. Decode sampled bitmap
            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
            }
            decoded = openStream(context, originalUriString)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return@withContext null

            // 3. Apply EXIF orientation
            val orientation = readExifOrientation(context, originalUriString)
            val matrix = orientationMatrix(orientation)
            oriented = if (matrix.isIdentity) {
                decoded
            } else {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            }
            if (oriented != decoded) {
                decoded.recycle()
                decoded = null
            }

            // 4. Scale to Preview (<= 1080px) and write WebP q80
            previewBmp = scaleDownToMax(oriented, PREVIEW_MAX_DIMENSION)
            if (previewBmp != oriented) {
                oriented.recycle()
                oriented = null
            }

            val format = webpFormat()
            FileOutputStream(previewFile).use { out ->
                previewBmp.compress(format, PREVIEW_QUALITY, out)
            }

            // 5. Chain-scale Preview -> Thumbnail (<= 256px) and write WebP q75
            thumbBmp = scaleDownToMax(previewBmp, THUMBNAIL_MAX_DIMENSION)
            FileOutputStream(thumbnailFile).use { out ->
                thumbBmp.compress(format, THUMBNAIL_QUALITY, out)
            }

            GeneratedImageVariants(
                previewPath = previewFile.absolutePath,
                thumbnailPath = thumbnailFile.absolutePath,
                previewSizeBytes = previewFile.length(),
                thumbnailSizeBytes = thumbnailFile.length()
            )
        } catch (e: Exception) {
            e.printStackTrace()
            if (previewFile.exists() && previewFile.length() == 0L) previewFile.delete()
            if (thumbnailFile.exists() && thumbnailFile.length() == 0L) thumbnailFile.delete()
            null
        } finally {
            if (thumbBmp != null && thumbBmp != previewBmp && !thumbBmp.isRecycled) thumbBmp.recycle()
            if (previewBmp != null && !previewBmp.isRecycled) previewBmp.recycle()
            if (oriented != null && !oriented.isRecycled) oriented.recycle()
            if (decoded != null && !decoded.isRecycled) decoded.recycle()
        }
    }

    suspend fun generateAndSaveThumbnail(
        context: Context,
        originalUriString: String,
        photoId: Long? = null,
        photoUrl: String? = null
    ): String? {
        val key = "${photoId ?: System.currentTimeMillis()}_${originalUriString.hashCode()}"
        return generateVariants(context, originalUriString, key)?.thumbnailPath
    }
}
