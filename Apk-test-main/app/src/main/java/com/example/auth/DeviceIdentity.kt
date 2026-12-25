package com.example.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest

data class DeviceInfo(
    val deviceId: String,
    val deviceName: String
) {
    val shortId: String
        get() = if (deviceId.length >= 10) {
            "${deviceId.take(4).uppercase()}-${deviceId.takeLast(4).uppercase()}"
        } else {
            deviceId.uppercase()
        }
}

object DeviceIdentity {
    @SuppressLint("HardwareIds")
    fun resolve(context: Context): DeviceInfo {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()

        val rawSeed = if (androidId.isNotBlank() && androidId != "9774d56d682e549c") {
            "pp_dev_${context.packageName}_$androidId"
        } else {
            "pp_hw_${Build.BRAND}_${Build.DEVICE}_${Build.MODEL}_${Build.HARDWARE}_${Build.FINGERPRINT}"
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawSeed.toByteArray(Charsets.UTF_8))
        val hexHash = digest.joinToString("") { "%02x".format(it) }.take(24)

        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        val model = Build.MODEL.orEmpty().trim()
        val displayModel = when {
            manufacturer.isBlank() && model.isBlank() -> "Android Device"
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model".trim()
        }.take(100)

        return DeviceInfo(
            deviceId = hexHash,
            deviceName = displayModel
        )
    }
}
