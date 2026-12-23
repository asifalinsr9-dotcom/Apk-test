package com.example.ui

import android.app.Application
import android.widget.FrameLayout
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.browser.BrowserSessionManager
import com.example.browser.RunnerSessionState
import com.example.data.AppDatabase
import com.example.data.CookieParser
import com.example.data.ProxyCategory
import com.example.data.ProxyEntity
import com.example.data.ProxyParser
import com.example.data.ProxyPoolMode
import com.example.data.ProxyProtocol
import com.example.data.ProxyRepository
import com.example.data.ProxyStatus
import com.example.data.RunnerSettings
import com.example.data.TrafficSource
import com.example.data.UrlParser
import com.example.network.LocalProxyServer
import com.example.network.ProxyChecker
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AppDatabase.getInstance(application)
    private val repository = ProxyRepository(application, database.proxyDao())
    private val localProxyServer = LocalProxyServer()
    val browserManager = BrowserSessionManager(application, localProxyServer)

    val proxies: StateFlow<List<ProxyEntity>> = repository.allProxies
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<RunnerSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RunnerSettings())

    val sessionState: StateFlow<RunnerSessionState> = browserManager.sessionState

    val slotPreviews: StateFlow<Map<Int, ImageBitmap>> = browserManager.slotPreviews

    val requestsRouted: StateFlow<Long> = localProxyServer.requestsRouted

    private val _isCheckingAll = MutableStateFlow(false)
    val isCheckingAll: StateFlow<Boolean> = _isCheckingAll.asStateFlow()

    private val _inspectedSlotIndex = MutableStateFlow<Int?>(null)
    val inspectedSlotIndex: StateFlow<Int?> = _inspectedSlotIndex.asStateFlow()

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    private val pendingSingleChecks = AtomicInteger(0)
    private val pendingLockedSingleIds = ConcurrentHashMap.newKeySet<Long>()
    private val pendingLockedSingleKeys = ConcurrentHashMap.newKeySet<String>()
    private var startAutomationJob: Job? = null

    fun clearMessage() {
        _uiMessage.value = null
    }

    fun updateTargetUrl(url: String) {
        viewModelScope.launch {
            repository.saveTargetUrl(url)
        }
    }

    fun updateVideoUrl(url: String) {
        viewModelScope.launch {
            repository.saveVideoUrl(url)
        }
    }

    fun updateTargetVideoViews(views: Int) {
        viewModelScope.launch {
            repository.saveTargetVideoViews(views.coerceIn(0, 1_000_000))
        }
    }

    fun selectVideoWatchDurationMinutes(minutes: Int) {
        viewModelScope.launch {
            repository.saveVideoWatchDurationMinutes(minutes.coerceIn(1, 30))
        }
    }

    fun selectProfileCount(count: Int) {
        if (count !in listOf(5, 10, 20)) return
        viewModelScope.launch {
            repository.saveProfileCount(count)
        }
    }

    fun setAllowDirectFallback(allow: Boolean) {
        viewModelScope.launch {
            repository.saveAllowDirectFallback(allow)
        }
    }

    fun selectTrafficSource(source: TrafficSource) {
        viewModelScope.launch {
            repository.saveTrafficSource(source)
        }
    }

    fun selectProxyPoolMode(mode: ProxyPoolMode) {
        viewModelScope.launch {
            repository.saveProxyPoolMode(mode)
        }
    }

    fun selectTargetBounceRateTenths(tenths: Int) {
        viewModelScope.launch {
            repository.saveTargetBounceRateTenths(tenths.coerceIn(0, 400))
        }
    }

    fun setAutoUtmEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.saveAutoUtmEnabled(enabled)
        }
    }

    fun selectAvgSessionDurationMinutes(minutes: Int) {
        viewModelScope.launch {
            repository.saveAvgSessionDurationMinutes(minutes.coerceIn(1, 10))
        }
    }

    fun setCookiesEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.saveCookiesEnabled(enabled)
            val parsed = if (enabled) CookieParser.parse(settings.value.rawCookies) else emptyList()
            browserManager.updateLiveCookies(parsed)
        }
    }

    fun saveAndApplyCookies(rawCookies: String, enableImmediately: Boolean = true) {
        val parsed = CookieParser.parse(rawCookies)
        viewModelScope.launch {
            repository.saveRawCookies(rawCookies)
            val shouldEnable = if (parsed.isNotEmpty() && enableImmediately) true else settings.value.cookiesEnabled
            if (shouldEnable != settings.value.cookiesEnabled) {
                repository.saveCookiesEnabled(shouldEnable)
            }
            val activeCookies = if (shouldEnable) parsed else emptyList()
            browserManager.updateLiveCookies(activeCookies)
            _uiMessage.value = if (parsed.isEmpty()) {
                "Cleared custom cookies."
            } else {
                "Saved ${parsed.size} cookie(s) for browser sessions."
            }
        }
    }

    fun injectCookiesToSlot(slotIndex: Int, rawCookies: String) {
        val parsed = CookieParser.parse(rawCookies)
        if (parsed.isEmpty()) {
            _uiMessage.value = "Enter valid cookies (name=value or JSON format)."
            return
        }
        browserManager.injectCookiesIntoSlot(slotIndex, parsed)
        _uiMessage.value = "Added ${parsed.size} cookie(s) to Browser #$slotIndex."
    }

    suspend fun readSlotCookies(slotIndex: Int): String = browserManager.readSlotCookies(slotIndex)

    fun addSingleProxy(
        host: String,
        portText: String,
        protocol: ProxyProtocol,
        username: String,
        password: String,
        category: ProxyCategory = ProxyCategory.SINGLE
    ) {
        val cleanHost = host.trim()
        val port = portText.trim().toIntOrNull()
        if (cleanHost.isEmpty() || port == null || port !in 1..65535) {
            _uiMessage.value = "Enter a valid host and port (1-65535)."
            return
        }

        viewModelScope.launch {
            val targetMode = if (category == ProxyCategory.SINGLE) {
                ProxyPoolMode.SINGLE
            } else {
                ProxyPoolMode.ROTATING
            }
            repository.saveProxyPoolMode(targetMode)

            val entity = ProxyEntity(
                host = cleanHost,
                port = port,
                protocol = protocol.name,
                username = username.trim(),
                password = password.trim(),
                status = ProxyStatus.CHECKING.name,
                category = category.name,
                isUsed = false
            )
            pendingSingleChecks.incrementAndGet()
            try {
                val newId = repository.addProxy(entity)
                val saved = entity.copy(id = newId)
                val result = ProxyChecker.checkProxy(saved)
                val geo = if (result.isLive && !result.exitIp.isNullOrBlank()) {
                    ProxyChecker.lookupIpGeo(
                        ip = result.exitIp,
                        countryHint = result.countryCode ?: ProxyChecker.parseCountryHintFromUsername(saved.username)
                    )
                } else null
                repository.updateCheckResult(newId, result)
                _uiMessage.value = if (result.isLive) {
                    val geoTag = geo?.summaryBadge?.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
                    "${category.label} $cleanHost:$port is LIVE (${result.latencyMs}ms${result.exitIp?.let { " • $it" } ?: ""}$geoTag)"
                } else {
                    "${category.label} $cleanHost:$port is DEAD (${result.error ?: "unreachable"})"
                }
            } finally {
                pendingSingleChecks.decrementAndGet()
            }
        }
    }

    fun addBulkProxies(
        rawLines: String,
        defaultProtocol: ProxyProtocol,
        category: ProxyCategory = ProxyCategory.SINGLE
    ) {
        val parsed = ProxyParser.parseLines(rawLines, defaultProtocol, category)
        if (parsed.isEmpty()) {
            _uiMessage.value = "No valid proxies found. Use host:port or protocol://user:pass@host:port"
            return
        }

        viewModelScope.launch {
            val targetMode = if (category == ProxyCategory.SINGLE) {
                ProxyPoolMode.SINGLE
            } else {
                ProxyPoolMode.ROTATING
            }
            repository.saveProxyPoolMode(targetMode)
            repository.addProxies(parsed)
            _uiMessage.value = "Added ${parsed.size} ${category.label} entries (Runner switched to ${targetMode.label}). Checking live status..."
            checkAllProxies(category)
        }
    }

    fun checkProxy(proxy: ProxyEntity) {
        if (proxy.isUsed) {
            _uiMessage.value = "Used Single Proxies are locked and cannot be reused."
            return
        }
        viewModelScope.launch {
            repository.markChecking(proxy.id)
            val result = ProxyChecker.checkProxy(proxy)
            if (result.isLive && !result.exitIp.isNullOrBlank()) {
                ProxyChecker.lookupIpGeo(
                    ip = result.exitIp,
                    countryHint = result.countryCode ?: ProxyChecker.parseCountryHintFromUsername(proxy.username)
                )
            }
            repository.updateCheckResult(proxy.id, result)
        }
    }

    fun checkAllProxies(category: ProxyCategory? = null) {
        if (_isCheckingAll.value) return
        viewModelScope.launch {
            _isCheckingAll.value = true
            try {
                val targets = if (category != null) {
                    repository.getUnusedProxiesByCategory(category)
                } else {
                    repository.getAllProxiesSnapshot().filter { !it.isUsed }
                }
                if (targets.isEmpty()) {
                    _uiMessage.value = if (category != null) {
                        "No ${category.label} entries to check."
                    } else {
                        "Add at least one proxy first."
                    }
                    return@launch
                }
                val semaphore = Semaphore(6)
                targets.forEach { repository.markChecking(it.id) }
                val results = targets.map { proxy ->
                    async {
                        semaphore.withPermit {
                            val res = ProxyChecker.checkProxy(proxy)
                            if (res.isLive && !res.exitIp.isNullOrBlank()) {
                                ProxyChecker.lookupIpGeo(
                                    ip = res.exitIp,
                                    countryHint = res.countryCode ?: ProxyChecker.parseCountryHintFromUsername(proxy.username)
                                )
                            }
                            repository.updateCheckResult(proxy.id, res)
                            res.isLive
                        }
                    }
                }.awaitAll()
                val liveCount = results.count { it }
                val label = category?.label ?: "Proxy"
                _uiMessage.value = "Check complete: $liveCount/${targets.size} $label LIVE"
            } finally {
                _isCheckingAll.value = false
            }
        }
    }

    fun deleteProxy(id: Long) {
        viewModelScope.launch {
            repository.deleteProxy(id)
        }
    }

    fun clearDeadProxies(category: ProxyCategory? = null) {
        viewModelScope.launch {
            if (category != null) {
                repository.deleteDeadProxiesByCategory(category)
                _uiMessage.value = "Removed dead ${category.label} entries."
            } else {
                repository.deleteDeadProxies()
                _uiMessage.value = "Removed all dead proxies."
            }
        }
    }

    fun clearUsedProxies() {
        viewModelScope.launch {
            repository.deleteUsedProxies()
            pendingLockedSingleIds.clear()
            pendingLockedSingleKeys.clear()
            _uiMessage.value = "Cleared all used single proxies."
        }
    }

    fun toggleStartStop() {
        if (sessionState.value.isRunning) {
            stopAutomation()
        } else {
            startAutomation()
        }
    }

    fun startAutomation() {
        val initialSettings = settings.value
        val parsedUrls = UrlParser.parseLinks(initialSettings.targetUrl)
        val parsedVideoUrls = UrlParser.parseLinks(initialSettings.videoUrl)
        if (parsedUrls.isEmpty() && parsedVideoUrls.isEmpty()) {
            _uiMessage.value = "Please enter at least one valid website or video link first."
            return
        }

        startAutomationJob?.cancel()
        startAutomationJob = viewModelScope.launch {
            // Wait briefly if newly added proxies are still finishing live check
            var waitSteps = 0
            while (
                waitSteps < 80 &&
                (_isCheckingAll.value ||
                    pendingSingleChecks.get() > 0 ||
                    proxies.value.any { !it.isUsed && it.statusEnum == ProxyStatus.CHECKING })
            ) {
                if (waitSteps == 3) {
                    _uiMessage.value = "Waiting for proxy live checks to finish before starting..."
                }
                delay(150L)
                waitSteps++
            }

            val currentSettings = settings.value
            val allProxies = proxies.value
            val rotatingLive = allProxies.filter {
                it.categoryEnum == ProxyCategory.ROTATING &&
                    !it.isUsed &&
                    it.statusEnum == ProxyStatus.LIVE
            }
            val singleLive = allProxies.filter {
                it.categoryEnum == ProxyCategory.SINGLE &&
                    !it.isUsed &&
                    it.id !in pendingLockedSingleIds &&
                    it.credentialKey !in pendingLockedSingleKeys &&
                    it.statusEnum == ProxyStatus.LIVE
            }.distinctBy { it.credentialKey }

            var mode = currentSettings.proxyPoolMode
            if (mode == ProxyPoolMode.ROTATING && rotatingLive.isEmpty() && singleLive.isNotEmpty()) {
                mode = ProxyPoolMode.SINGLE
                repository.saveProxyPoolMode(ProxyPoolMode.SINGLE)
                _uiMessage.value = "Auto-selected Single Proxy pool (${singleLive.size} unused live)."
            }

            val liveList = when (mode) {
                ProxyPoolMode.ROTATING -> rotatingLive
                ProxyPoolMode.SINGLE -> singleLive
            }

            if (liveList.isEmpty() && !currentSettings.allowDirectFallback) {
                _uiMessage.value = when (mode) {
                    ProxyPoolMode.ROTATING -> "No LIVE Rotating proxies found. Add a Rotating proxy or enable Direct Fallback."
                    ProxyPoolMode.SINGLE -> "No unused LIVE Single proxies left. Add fresh Single proxies or enable Direct Fallback."
                }
                return@launch
            }

            val customCookies = if (currentSettings.cookiesEnabled) {
                CookieParser.parse(currentSettings.rawCookies)
            } else {
                emptyList()
            }

            val startVideoUrls = UrlParser.parseLinks(currentSettings.videoUrl)
            browserManager.startAutomation(
                targetUrls = parsedUrls,
                videoUrls = startVideoUrls,
                targetVideoViews = currentSettings.targetVideoViews,
                videoWatchDurationMinutes = currentSettings.videoWatchDurationMinutes,
                profileCount = currentSettings.profileCount,
                liveProxies = liveList,
                customCookies = customCookies,
                trafficSource = currentSettings.trafficSource,
                proxyPoolMode = mode,
                allowDirectFallback = currentSettings.allowDirectFallback,
                targetBounceRateTenths = currentSettings.targetBounceRateTenths,
                autoUtmEnabled = currentSettings.autoUtmEnabled,
                avgSessionDurationMinutes = currentSettings.avgSessionDurationMinutes,
                onSingleProxyUsed = { proxyId, exitIp ->
                    pendingLockedSingleIds.add(proxyId)
                    proxies.value.firstOrNull { it.id == proxyId }?.let { entity ->
                        pendingLockedSingleKeys.add(entity.credentialKey)
                    }
                    viewModelScope.launch {
                        repository.markProxyUsed(proxyId, exitIp)
                    }
                }
            )
        }
    }

    fun stopAutomation() {
        startAutomationJob?.cancel()
        startAutomationJob = null
        _inspectedSlotIndex.value = null
        browserManager.stopAutomation()
    }

    fun openInspector(slotIndex: Int) {
        _inspectedSlotIndex.value = slotIndex
    }

    fun closeInspector() {
        val currentSlot = _inspectedSlotIndex.value ?: return
        _inspectedSlotIndex.value = null
        browserManager.detachInspectorHost(currentSlot)
    }

    fun registerBackgroundHost(container: FrameLayout) {
        browserManager.registerBackgroundHost(container)
    }

    fun attachInspectorHost(slotIndex: Int, container: FrameLayout) {
        browserManager.attachInspectorHost(slotIndex, container)
    }

    fun refreshBrowserIp(slotIndex: Int) {
        browserManager.refreshBrowserWithNewIp(slotIndex)
    }

    fun reloadBrowser(slotIndex: Int) {
        browserManager.reloadSlot(slotIndex)
    }

    override fun onCleared() {
        super.onCleared()
        browserManager.stopAutomation()
    }
}
