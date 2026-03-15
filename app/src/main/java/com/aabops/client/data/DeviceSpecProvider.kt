package com.aabops.client.data

import android.content.Context
import android.os.Build
import com.aabops.client.data.api.DeviceSpec

fun Context.buildDeviceSpec(): DeviceSpec {
    val config = resources.configuration
    val metrics = resources.displayMetrics
    val abis = Build.SUPPORTED_ABIS.toList()
    val locales = (0 until config.locales.size()).map {
        config.locales[it].toLanguageTag()
    }.ifEmpty { listOf("en") }

    return DeviceSpec(
        supportedAbis = abis,
        supportedLocales = locales,
        screenDensity = metrics.densityDpi,
        sdkVersion = Build.VERSION.SDK_INT
    )
}