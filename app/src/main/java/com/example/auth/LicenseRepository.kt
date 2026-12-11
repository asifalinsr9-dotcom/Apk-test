package com.example.auth

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom
import java.util.Date

class LicenseRepository(
    private val db: FirebaseFirestore
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.let { appCtx ->
                val resId = appCtx.resources.getIdentifier("firestore_database_id", "string", appCtx.packageName)
                if (resId != 0) appCtx.getString(resId) else "ai-studio-android-proxypul-f11642d1-b7ea-4eae-baf0-9fbfdabeafa0"
            }
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google first.")
    }

    suspend fun checkAdminAccess(): Boolean {
        val user = auth.currentUser ?: return false
        if (user.email.equals(BOOTSTRAP_ADMIN_EMAIL, ignoreCase = true) && user.isEmailVerified) {
            return true
        }
        return runCatching {
            val snap = db.collection("admins").document(user.uid).get().await()
            snap.exists()
        }.getOrDefault(false)
    }

    suspend fun activateAndBindKey(
        rawKey: String,
        deviceInfo: DeviceInfo
    ): Result<LicenseKey> {
        val keyCode = sanitizeKey(rawKey)
        if (!VALID_ID_REGEX.matches(keyCode)) {
            return Result.failure(IllegalArgumentException("Enter a valid license key (e.g. PP-XXXX-XXXX)."))
        }
        val docPath = "licenses/$keyCode"
        return try {
            val uid = requireUserId()
            val email = auth.currentUser?.email.orEmpty().take(120)
            val docRef = db.collection("licenses").document(keyCode)
            val snapshot = docRef.get().await()
            if (!snapshot.exists()) {
                return Result.failure(IllegalArgumentException("Invalid license key. Key not found."))
            }
            val license = snapshot.toObject(
                LicenseKey::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return Result.failure(IllegalStateException("Unable to read license key details."))

            if (license.status != "active") {
                return Result.failure(IllegalStateException("This license key has been disabled by admin."))
            }
            if (license.checkExpired()) {
                return Result.failure(IllegalStateException("This license key has expired."))
            }

            if (license.boundDeviceId.isBlank() && license.boundUid.isBlank()) {
                docRef.update(
                    mapOf(
                        "boundDeviceId" to deviceInfo.deviceId,
                        "boundDeviceName" to deviceInfo.deviceName,
                        "boundUid" to uid,
                        "boundEmail" to email,
                        "lastSeenAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                val updated = docRef.get().await().toObject(
                    LicenseKey::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ) ?: license.copy(
                    id = keyCode,
                    boundDeviceId = deviceInfo.deviceId,
                    boundDeviceName = deviceInfo.deviceName,
                    boundUid = uid,
                    boundEmail = email
                )
                Result.success(updated)
            } else if (license.boundDeviceId == deviceInfo.deviceId && license.boundUid == uid) {
                docRef.update(
                    mapOf(
                        "lastSeenAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                Result.success(license)
            } else if (license.boundDeviceId != deviceInfo.deviceId) {
                val otherModel = license.boundDeviceName.ifBlank { "another device" }
                Result.failure(
                    IllegalStateException("This key is locked to $otherModel. Ask admin to reset device lock.")
                )
            } else {
                Result.failure(
                    IllegalStateException("This key is bound to another Google account (${license.boundEmail.ifBlank { "owner" }}).")
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            val msg = if (e is FirebaseFirestoreException &&
                e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            ) {
                "Access denied: key is already locked to another user or device."
            } else {
                e.localizedMessage ?: "Failed to verify license key."
            }
            Result.failure(IllegalStateException(msg, e))
        }
    }

    fun observeLicense(keyCode: String): Flow<LicenseKey?> = flow {
        val uid = requireUserId()
        val cleanKey = sanitizeKey(keyCode)
        val path = "licenses/$cleanKey"
        emitAll(
            db.collection("licenses").document(cleanKey)
                .snapshots()
                .map { snapshot ->
                    if (!snapshot.exists()) null
                    else snapshot.toObject(
                        LicenseKey::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeAllLicenses(): Flow<List<LicenseKey>> = flow {
        val uid = requireUserId()
        emitAll(
            db.collection("licenses")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        LicenseKey::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.LIST, "licenses")
                    }
                    throw error
                }
        )
    }

    suspend fun createLicenseKey(
        customKey: String?,
        label: String,
        expiryDays: Int?
    ): Result<LicenseKey> {
        val cleanLabel = label.trim().ifBlank { "Client" }.take(80)
        val keyCode = customKey?.let { sanitizeKey(it) }?.takeIf { it.isNotBlank() } ?: generateRandomKeyCode()
        if (!VALID_ID_REGEX.matches(keyCode)) {
            return Result.failure(IllegalArgumentException("Key may only contain letters, numbers, and hyphens (min 3 chars)."))
        }
        val docPath = "licenses/$keyCode"
        return try {
            requireUserId()
            val docRef = db.collection("licenses").document(keyCode)
            val existingSnap = docRef.get().await()
            if (existingSnap.exists()) {
                return Result.failure(IllegalArgumentException("Key $keyCode already exists."))
            }
            val expiresAtTs = expiryDays?.takeIf { it > 0 }?.let { days ->
                val futureMs = System.currentTimeMillis() + days.toLong() * 86_400_000L
                Timestamp(Date(futureMs))
            }
            val payload = mutableMapOf<String, Any?>(
                "label" to cleanLabel,
                "status" to "active",
                "boundDeviceId" to "",
                "boundDeviceName" to "",
                "boundUid" to "",
                "boundEmail" to "",
                "maxDevices" to 1L,
                "expiresAt" to expiresAtTs,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            docRef.set(payload).await()
            Result.success(
                LicenseKey(
                    id = keyCode,
                    label = cleanLabel,
                    status = "active",
                    expiresAt = expiresAtTs
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleLicenseStatus(keyCode: String, currentStatus: String): Result<Unit> {
        val cleanKey = sanitizeKey(keyCode)
        val nextStatus = if (currentStatus == "active") "disabled" else "active"
        val docPath = "licenses/$cleanKey"
        return try {
            requireUserId()
            db.collection("licenses").document(cleanKey)
                .update(
                    mapOf(
                        "status" to nextStatus,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun resetDeviceLock(keyCode: String): Result<Unit> {
        val cleanKey = sanitizeKey(keyCode)
        val docPath = "licenses/$cleanKey"
        return try {
            requireUserId()
            db.collection("licenses").document(cleanKey)
                .update(
                    mapOf(
                        "boundDeviceId" to "",
                        "boundDeviceName" to "",
                        "boundUid" to "",
                        "boundEmail" to "",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteLicenseKey(keyCode: String): Result<Unit> {
        val cleanKey = sanitizeKey(keyCode)
        val docPath = "licenses/$cleanKey"
        return try {
            requireUserId()
            db.collection("licenses").document(cleanKey).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    companion object {
        const val BOOTSTRAP_ADMIN_EMAIL = "asifalinsr9@gmail.com"
        private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{3,128}$")
        private const val KEY_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val secureRandom = SecureRandom()

        fun sanitizeKey(raw: String): String {
            return raw.trim().uppercase().replace(" ", "")
        }

        fun generateRandomKeyCode(): String {
            fun block(len: Int): String = buildString {
                repeat(len) { append(KEY_CHARS[secureRandom.nextInt(KEY_CHARS.length)]) }
            }
            return "PP-${block(4)}-${block(4)}-${block(4)}"
        }
    }
}
