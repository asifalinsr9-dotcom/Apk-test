package com.example.auth

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class LicenseKey(
    @DocumentId val id: String = "",
    val label: String = "",
    val status: String = "active",
    val boundDeviceId: String = "",
    val boundDeviceName: String = "",
    val boundUid: String = "",
    val boundEmail: String = "",
    val maxDevices: Long = 1L,
    val expiresAt: Timestamp? = null,
    val lastSeenAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun checkActiveNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (status != "active") return false
        val exp = expiresAt ?: return true
        return exp.toDate().time > nowMs
    }

    fun checkExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        val exp = expiresAt ?: return false
        return exp.toDate().time <= nowMs
    }
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

sealed interface LicenseGateState {
    data object Checking : LicenseGateState
    data class Locked(
        val prefillKey: String = "",
        val errorMessage: String? = null
    ) : LicenseGateState

    data class Unlocked(
        val activeKeyCode: String,
        val license: LicenseKey?,
        val adminBypass: Boolean = false
    ) : LicenseGateState
}
