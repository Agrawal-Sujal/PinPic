package com.sunflower.pinpic.data.remote

import android.content.Context
import android.net.Uri
import com.sunflower.pinpic.data.remote.api.S3Api
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import javax.inject.Inject

class ImageUploader @Inject constructor(
    private val s3Api: S3Api,
    @ApplicationContext private val context: Context
) {

    suspend fun uploadPhotoToPresignedUrl(
        presignedUrl: String,
        imageUri: Uri,
        overrideMimeType: String? = null
    ): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                // 1. Resolve MIME type (must match what was signed on the server)
                val mimeType = overrideMimeType ?: try {
                    context.contentResolver.getType(imageUri)
                } catch (_: Exception) {
                    null
                } ?: when {
                    imageUri.toString().lowercase().endsWith(".webp") -> "image/webp"
                    imageUri.toString().lowercase().endsWith(".png") -> "image/png"
                    else -> "image/jpeg"
                }
                val mediaType = mimeType.toMediaTypeOrNull()

                // 2. Stream directly from File or ContentResolver without loading whole file into RAM
                val localFile = when (imageUri.scheme) {
                    null, "file" -> (imageUri.path ?: imageUri.toString()).let(::File).takeIf(File::exists)
                    else -> null
                }
                val requestBody: RequestBody = if (localFile != null) {
                    localFile.asRequestBody(mediaType)
                } else {
                    val contentLength = try {
                        context.contentResolver.openAssetFileDescriptor(imageUri, "r")?.use { it.length } ?: -1L
                    } catch (_: Exception) {
                        -1L
                    }
                    object : RequestBody() {
                        override fun contentType(): MediaType? = mediaType
                        override fun contentLength(): Long = contentLength
                        override fun writeTo(sink: BufferedSink) {
                            val stream = context.contentResolver.openInputStream(imageUri)
                                ?: throw IllegalArgumentException("Could not open stream for URI: $imageUri")
                            stream.use { input ->
                                input.source().use { source ->
                                    sink.writeAll(source)
                                }
                            }
                        }
                    }
                }

                // 3. Send directly to the pre-signed destination
                val response = s3Api.uploadToPresignedUrl(
                    uploadUrl = presignedUrl,
                    contentType = mimeType,
                    imageBody = requestBody
                )

                response.isSuccessful
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }
}