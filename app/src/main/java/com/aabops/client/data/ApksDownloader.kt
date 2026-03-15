package com.aabops.client.data

import com.aabops.client.data.api.DeviceSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class ApksDownloader(private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(120, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()
) {

    sealed class DownloadResult {
        data class Success(val file: File) : DownloadResult()
        data class Error(val message: String, val cause: Throwable? = null) : DownloadResult()
    }

    suspend fun download(
        baseUrl: String,
        bundleId: String,
        deviceSpec: DeviceSpec,
        outputFile: File,
        onProgress: (downloaded: Long, total: Long?) -> Unit
    ): DownloadResult = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/api/bundles/$bundleId/build-apks"
        val json = JSONObject().apply {
            put("deviceSpec", JSONObject().apply {
                put("supportedAbis", org.json.JSONArray(deviceSpec.supportedAbis))
                put("supportedLocales", org.json.JSONArray(deviceSpec.supportedLocales))
                put("screenDensity", deviceSpec.screenDensity)
                put("sdkVersion", deviceSpec.sdkVersion)
            })
        }
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(url)
            .post(body)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext DownloadResult.Error(
                        response.message ?: "Request failed (${response.code})"
                    )
                }
                val body = response.body ?: return@withContext DownloadResult.Error("Empty response")
                val total = body.contentLength()
                var downloaded = 0L
                body.byteStream().use { input ->
                    outputFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var bytes = input.read(buffer)
                        while (bytes >= 0) {
                            output.write(buffer, 0, bytes)
                            downloaded += bytes
                            onProgress(downloaded, if (total >= 0) total else null)
                            bytes = input.read(buffer)
                        }
                    }
                }
                DownloadResult.Success(outputFile)
            }
        } catch (e: Exception) {
            if (outputFile.exists()) outputFile.delete()
            DownloadResult.Error(e.message ?: "Download failed", e)
        }
    }
}