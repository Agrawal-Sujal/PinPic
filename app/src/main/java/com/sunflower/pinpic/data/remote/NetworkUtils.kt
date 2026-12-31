package com.sunflower.pinpic.data.remote

import android.util.Log
import com.sunflower.pinpic.common.Result
import com.sunflower.pinpic.data.remote.dto.ErrorResponse
import kotlinx.serialization.json.Json
import retrofit2.Response

private val errorJson = Json { ignoreUnknownKeys = true }

suspend fun <T> parseResponse(
    apiCall: suspend () -> Response<T>
): Result<T> {
    return try {
        val response = apiCall()

        Log.d("TAG",response.toString())

        if (response.isSuccessful) {
            val body = response.body()
            if (body != null) {
                Result.Success(body)
            } else if (response.code() == 204) {
                @Suppress("UNCHECKED_CAST")
                val unitResult = Unit as? T
                if (unitResult != null) {
                    Result.Success(unitResult)
                } else {
                    Result.Error("Empty response body")
                }
            } else {
                Result.Error("Empty response body")
            }
        } else {
            val errorBody = response.errorBody()?.string()
            Log.d("TAG",errorBody.toString())

            val errorMessage = try {
                if (errorBody != null) {
                    val errorResponse = errorJson.decodeFromString<ErrorResponse>(errorBody)
                    errorResponse.error
                } else {
                    "Unknown error"
                }
            } catch (_: Exception) {
                "Failed to parse error response"
            }
            Result.Error(errorMessage)
        }
    } catch (e: Exception) {
        Result.Error(e.message ?: "Network error occurred")
    }
}
