package com.aabops.client.data

import com.aabops.client.data.api.AabOpsApi
import com.aabops.client.data.api.BundleMetadata
import java.io.IOException

sealed class Result<out T> {
    data class Success<T>(val data: T) : Result<T>()
    data class Error(val message: String, val cause: Throwable? = null) : Result<Nothing>()
}

class BundlesRepository(
    private val apiProvider: () -> AabOpsApi
) {

    suspend fun listBundles(): Result<List<BundleMetadata>> {
        val api = apiProvider()
        return try {
            val response = api.listBundles()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) Result.Success(body.bundles)
                else Result.Error("Empty response")
            } else {
                Result.Error(response.message() ?: "Request failed (${response.code()})")
            }
        } catch (e: IOException) {
            Result.Error("Network error", e)
        } catch (e: Exception) {
            Result.Error(e.message ?: "Unknown error", e)
        }
    }
}