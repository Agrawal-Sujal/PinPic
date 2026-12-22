package com.sunflower.pinpic.data.remote.api

import com.sunflower.pinpic.data.remote.dto.LocationSuggestionDto
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query

interface LocationApi {
    @GET("locations/search")
    suspend fun searchLocations(
        @Header("Authorization") bearerToken: String,
        @Query("query") query: String,
        @Query("limit") limit: Int = 6
    ): Response<List<LocationSuggestionDto>>
}
