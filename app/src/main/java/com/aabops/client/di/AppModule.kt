package com.aabops.client.di

import com.aabops.client.BuildConfig
import com.aabops.client.data.BundlesRepository
import com.aabops.client.data.api.AabOpsApi
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object AppModule {

    private var repository: BundlesRepository? = null
    private var api: AabOpsApi? = null

    fun api(): AabOpsApi {
        return api ?: run {
            val baseUrl = BuildConfig.API_BASE_URL
            val client = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .apply {
                    if (BuildConfig.DEBUG) {
                        addInterceptor(HttpLoggingInterceptor().setLevel(HttpLoggingInterceptor.Level.BODY))
                    }
                }
                .build()
            val retrofit = Retrofit.Builder()
                .baseUrl(baseUrl.trimEnd('/') + "/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
            retrofit.create(AabOpsApi::class.java).also { api = it }
        }
    }

    fun repository(): BundlesRepository {
        return repository ?: BundlesRepository(apiProvider = { api() })
            .also { repository = it }
    }
}