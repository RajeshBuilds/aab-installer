package com.aabops.client.data.api

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

interface AabOpsApi {
    @GET("api/bundles")
    suspend fun listBundles(): Response<BundleListResponse>

    @POST("api/bundles/{id}/build-apks")
    suspend fun buildApks(
        @Path("id") bundleId: String,
        @Body request: BuildApksRequest
    ): Response<ResponseBody>
}