package com.aabops.client.data.api

import com.google.gson.annotations.SerializedName

data class BundleMetadata(
    val id: String,
    val name: String,
    @SerializedName("packageName") val packageName: String,
    @SerializedName("originalFilename") val originalFilename: String,
    @SerializedName("versionName") val versionName: String,
    @SerializedName("versionCode") val versionCode: String,
    @SerializedName("uploadedAt") val uploadedAt: String,
    @SerializedName("fileSizeBytes") val fileSizeBytes: Long
)

data class BundleListResponse(
    val bundles: List<BundleMetadata>
)

data class DeviceSpec(
    @SerializedName("supportedAbis") val supportedAbis: List<String>,
    @SerializedName("supportedLocales") val supportedLocales: List<String>,
    @SerializedName("screenDensity") val screenDensity: Int,
    @SerializedName("sdkVersion") val sdkVersion: Int
)

data class BuildApksRequest(
    val deviceSpec: DeviceSpec
)