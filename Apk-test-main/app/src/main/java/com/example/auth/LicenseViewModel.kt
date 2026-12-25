package com.example.auth

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProxyRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LicenseViewModel(
    private val licenseRepository: LicenseRepository,
    private val proxyRepository: ProxyRepository,
    private val currentUserId: String,
    val deviceInfo: DeviceInfo
) : ViewModel() {

    private val _gateState = MutableStateFlow<LicenseGateState>(LicenseGateState.Checking)
    val gateState: StateFlow<LicenseGateState> = _gateState.asStateFlow()

    private val _isAdmin = MutableStateFlow(false)
    val isAdmin: StateFlow<Boolean> = _isAdmin.asStateFlow()

    private val _isSubmitting = MutableStateFlow(false)
    val isSubmitting: StateFlow<Boolean> = _isSubmitting.asStateFlow()

    private val _adminActionMessage = MutableStateFlow<String?>(null)
    val adminActionMessage: StateFlow<String?> = _adminActionMessage.asStateFlow()

    private val _allLicensesState = MutableStateFlow<UiState<List<LicenseKey>>>(UiState.Loading)
    val allLicensesState: StateFlow<UiState<List<LicenseKey>>> = _allLicensesState.asStateFlow()

    private var activeLicenseObserverJob: Job? = null
    private var adminLicensesObserverJob: Job? = null

    init {
        initializeSession()
    }

    private fun initializeSession() {
        viewModelScope.launch {
            val admin = licenseRepository.checkAdminAccess()
            _isAdmin.value = admin
            if (admin) {
                startAdminLicensesObserver()
            }
            val savedKey = runCatching { proxyRepository.settings.first().savedLicenseKey }.getOrDefault("")
            if (savedKey.isNotBlank()) {
                val result = licenseRepository.activateAndBindKey(savedKey, deviceInfo)
                if (result.isSuccess) {
                    val license = result.getOrThrow()
                    enterUnlockedState(license.id, license, adminBypass = false)
                } else {
                    proxyRepository.saveLicenseKey("")
                    _gateState.value = LicenseGateState.Locked(
                        prefillKey = savedKey,
                        errorMessage = result.exceptionOrNull()?.message
                    )
                }
            } else {
                _gateState.value = LicenseGateState.Locked()
            }
        }
    }

    fun activateKey(rawKey: String) {
        if (_isSubmitting.value) return
        viewModelScope.launch {
            _isSubmitting.value = true
            val result = licenseRepository.activateAndBindKey(rawKey, deviceInfo)
            _isSubmitting.value = false
            if (result.isSuccess) {
                val license = result.getOrThrow()
                proxyRepository.saveLicenseKey(license.id)
                enterUnlockedState(license.id, license, adminBypass = false)
            } else {
                val clean = LicenseRepository.sanitizeKey(rawKey)
                _gateState.value = LicenseGateState.Locked(
                    prefillKey = clean,
                    errorMessage = result.exceptionOrNull()?.message ?: "License check failed"
                )
            }
        }
    }

    fun enterAdminMode() {
        if (!_isAdmin.value) return
        activeLicenseObserverJob?.cancel()
        activeLicenseObserverJob = null
        _gateState.value = LicenseGateState.Unlocked(
            activeKeyCode = "ADMIN-MODE",
            license = null,
            adminBypass = true
        )
    }

    fun stopAllObserversBeforeSignOut() {
        activeLicenseObserverJob?.cancel()
        activeLicenseObserverJob = null
        adminLicensesObserverJob?.cancel()
        adminLicensesObserverJob = null
    }

    private fun enterUnlockedState(
        keyCode: String,
        license: LicenseKey?,
        adminBypass: Boolean
    ) {
        _gateState.value = LicenseGateState.Unlocked(
            activeKeyCode = keyCode,
            license = license,
            adminBypass = adminBypass
        )
        if (!adminBypass) {
            startLiveLicenseWatcher(keyCode)
        }
    }

    private fun startLiveLicenseWatcher(keyCode: String) {
        activeLicenseObserverJob?.cancel()
        activeLicenseObserverJob = viewModelScope.launch {
            licenseRepository.observeLicense(keyCode)
                .map<LicenseKey?, UiState<LicenseKey?>> { UiState.Success(it) }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    Log.w("LicenseVM", "License observer error", firestoreError ?: error)
                    emit(UiState.Error((firestoreError ?: error).message ?: "License verification lost"))
                }
                .collect { state ->
                    when (state) {
                        is UiState.Loading -> Unit
                        is UiState.Error -> {
                            _gateState.value = LicenseGateState.Locked(
                                prefillKey = keyCode,
                                errorMessage = state.message
                            )
                        }
                        is UiState.Success -> {
                            val live = state.data
                            val revokeReason = when {
                                live == null -> "Your license key was removed by admin."
                                live.status != "active" -> "Your license key was disabled by admin."
                                live.checkExpired() -> "Your license key has expired."
                                live.boundDeviceId.isBlank() -> "Device lock was reset by admin. Please re-activate your key."
                                live.boundDeviceId != deviceInfo.deviceId -> "Key was reassigned to another device."
                                live.boundUid != currentUserId -> "Key was bound to a different account."
                                else -> null
                            }
                            if (revokeReason != null) {
                                proxyRepository.saveLicenseKey("")
                                activeLicenseObserverJob?.cancel()
                                _gateState.value = LicenseGateState.Locked(
                                    prefillKey = keyCode,
                                    errorMessage = revokeReason
                                )
                            } else {
                                _gateState.value = LicenseGateState.Unlocked(
                                    activeKeyCode = keyCode,
                                    license = live,
                                    adminBypass = false
                                )
                            }
                        }
                    }
                }
        }
    }

    private fun startAdminLicensesObserver() {
        adminLicensesObserverJob?.cancel()
        adminLicensesObserverJob = viewModelScope.launch {
            licenseRepository.observeAllLicenses()
                .map<List<LicenseKey>, UiState<List<LicenseKey>>> { UiState.Success(it) }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val root = firestoreError ?: error
                    emit(UiState.Error(root.message ?: "Failed to load licenses"))
                }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5000L),
                    initialValue = UiState.Loading
                )
                .collect { state ->
                    _allLicensesState.value = state
                }
        }
    }

    fun clearAdminMessage() {
        _adminActionMessage.value = null
    }

    fun createLicense(customKey: String, label: String, expiryDaysText: String) {
        viewModelScope.launch {
            val days = expiryDaysText.trim().toIntOrNull()?.takeIf { it > 0 }
            val result = licenseRepository.createLicenseKey(customKey, label, days)
            _adminActionMessage.value = if (result.isSuccess) {
                "Created key: ${result.getOrThrow().id}"
            } else {
                result.exceptionOrNull()?.message ?: "Failed to create key"
            }
        }
    }

    fun toggleLicenseStatus(license: LicenseKey) {
        viewModelScope.launch {
            val res = licenseRepository.toggleLicenseStatus(license.id, license.status)
            _adminActionMessage.value = if (res.isSuccess) {
                val next = if (license.status == "active") "disabled" else "active"
                "Key ${license.id} is now $next"
            } else {
                res.exceptionOrNull()?.message ?: "Failed to update key"
            }
        }
    }

    fun resetDeviceLock(license: LicenseKey) {
        viewModelScope.launch {
            val res = licenseRepository.resetDeviceLock(license.id)
            _adminActionMessage.value = if (res.isSuccess) {
                "Device lock reset for ${license.id}"
            } else {
                res.exceptionOrNull()?.message ?: "Failed to reset device lock"
            }
        }
    }

    fun deleteLicense(license: LicenseKey) {
        viewModelScope.launch {
            val res = licenseRepository.deleteLicenseKey(license.id)
            _adminActionMessage.value = if (res.isSuccess) {
                "Deleted key ${license.id}"
            } else {
                res.exceptionOrNull()?.message ?: "Failed to delete key"
            }
        }
    }
}
