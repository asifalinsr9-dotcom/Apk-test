package com.example.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.data.CustomCookie
import com.example.data.ProxyEntity
import com.example.data.ProxyPoolMode
import com.example.data.TrafficSource
import com.example.network.IpGeoInfo
import com.example.network.LocalProxyServer
import com.example.network.ProxyChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.random.Random

enum class BrowserPhase(val label: String) {
    LOADING("Loading Page"),
    CHANGING_IP("Changing IP"),
    WAITING_10S("Initial Wait"),
    ARTICLE_WAIT_30S("Article Wait"),
    SCROLLING("Human Scroll"),
    PAUSED("Reading Pause"),
    COMPLETED("Rotating"),
    ERROR("Load Error")
}

enum class SessionArchetype(
    val label: String,
    val durationRange: IntRange,
    val scrollUpChance: Int,
    val maxArticleHops: Int,
    val isBounce: Boolean = false
) {
    QUICK_BOUNCE("Quick Bounce", 3..6, 10, 0, isBounce = true),
    BRIEF_READ("Brief Read", 75..125, 18, 1),
    STANDARD_READ("Standard Read", 175..245, 25, 2),
    SKIM_HOPPER("Multi-Page Skim", 125..185, 20, 3),
    DEEP_EXPLORER("Deep Read", 230..310, 32, 3)
}

data class BrowserProfileState(
    val id: String,
    val index: Int,
    val generation: Int = 1,
    val isArticleExplorer: Boolean = false,
    val isVideoSession: Boolean = false,
    val articleOpened: Boolean = false,
    val fingerprint: BrowserFingerprint,
    val assignedProxy: ProxyEntity?,
    val currentExitIp: String? = null,
    val ipGeoInfo: IpGeoInfo? = null,
    val sessionArchetype: SessionArchetype = SessionArchetype.STANDARD_READ,
    val initialWaitSeconds: Int = 8,
    val pagesVisitedCount: Int = 1,
    val customCookieCount: Int = 0,
    val trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH,
    val phase: BrowserPhase = BrowserPhase.LOADING,
    val phaseRemainingSeconds: Int = 8,
    val totalScrollSeconds: Int = 130,
    val scrollElapsedSeconds: Int = 0,
    val loadProgress: Int = 0,
    val pageTitle: String = "",
    val currentUrl: String = "",
    val scrollDirection: String = "Down",
    val lastError: String? = null
)

data class SessionLogEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val message: String,
    val isWarning: Boolean = false
)

data class RunnerSessionState(
    val isRunning: Boolean = false,
    val currentCycle: Int = 0,
    val totalRotations: Int = 0,
    val targetUrl: String = "",
    val profileCount: Int = 5,
    val activeCookiesCount: Int = 0,
    val trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH,
    val proxyPoolMode: ProxyPoolMode = ProxyPoolMode.ROTATING,
    val usingProxyTunnel: Boolean = false,
    val localTunnelPort: Int? = null,
    val targetBounceRateTenths: Int = 200,
    val avgSessionDurationMinutes: Int = 3,
    val engagedSessionsCount: Int = 0,
    val bouncedSessionsCount: Int = 0,
    val targetVideoViews: Int = 0,
    val videoViewsCompleted: Int = 0,
    val videoWatchDurationMinutes: Int = 3,
    val profiles: List<BrowserProfileState> = emptyList(),
    val logs: List<SessionLogEntry> = emptyList()
) {
    val completedSessionsCount: Int
        get() = engagedSessionsCount + bouncedSessionsCount

    val actualEngagementRatePercent: Float
        get() = if (completedSessionsCount == 0) {
            (1000 - targetBounceRateTenths.coerceIn(0, 400)) / 10f
        } else {
            (engagedSessionsCount * 100f) / completedSessionsCount
        }

    val actualBounceRatePercent: Float
        get() = if (completedSessionsCount == 0) {
            targetBounceRateTenths.coerceIn(0, 400) / 10f
        } else {
            (bouncedSessionsCount * 100f) / completedSessionsCount
        }
}

class BrowserSessionManager(
    private val appContext: Context,
    private val localProxyServer: LocalProxyServer
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var masterJob: Job? = null

    init {
        FingerprintGenerator.init(appContext)
    }

    private val activeWebViews = ConcurrentHashMap<Int, WebView>() // keyed by slot index (1..N)
    private val slotProfileIds = ConcurrentHashMap<Int, String>()
    private val activeSlotIps = ConcurrentHashMap<Int, String>()
    private val activeSlotProxyIds = ConcurrentHashMap<Int, Long>()
    private val sessionUsedIps = ConcurrentHashMap.newKeySet<String>()
    private val verifiedProxyIps = ConcurrentHashMap<Long, String>()
    private val slotHttpClients = ConcurrentHashMap<Int, OkHttpClient>()
    private val profileAnalyticsCookies = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    private val ioBridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slotIpVerifiedUnique = ConcurrentHashMap<Int, Boolean>()
    private val consumedSingleProxyIds = ConcurrentHashMap.newKeySet<Long>()
    private val consumedSingleProxyKeys = ConcurrentHashMap.newKeySet<String>()
    private val ipAllocationMutex = Mutex()
    private var latestLiveProxies: List<ProxyEntity> = emptyList()
    private var activeCustomCookies: List<CustomCookie> = emptyList()
    private var activeTrafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH
    private var activeProxyPoolMode: ProxyPoolMode = ProxyPoolMode.ROTATING
    private var activeAllowDirectFallback: Boolean = true
    private var activeTargetBounceRateTenths: Int = 200
    private var activeAvgSessionDurationMinutes: Int = 3
    private var activeAutoUtmEnabled: Boolean = true
    private var activeVideoUrls: Set<String> = emptySet()
    private var activeTargetVideoViews: Int = 0
    private var activeVideoWatchDurationMinutes: Int = 3
    private val pacingLock = Any()
    private var plannedSessionsCount: Int = 0
    private var plannedBouncesCount: Int = 0
    private var lastBounceSequenceIndex: Int = -10
    private var onSingleProxyUsedCallback: ((Long, String?) -> Unit)? = null
    private var directSessionIp: String? = null

    private var backgroundHost: FrameLayout? = null
    private var inspectorHost: FrameLayout? = null
    private var inspectedSlotIndex: Int? = null

    private val _sessionState = MutableStateFlow(RunnerSessionState())
    val sessionState: StateFlow<RunnerSessionState> = _sessionState.asStateFlow()

    private val _slotPreviews = MutableStateFlow<Map<Int, ImageBitmap>>(emptyMap())
    val slotPreviews: StateFlow<Map<Int, ImageBitmap>> = _slotPreviews.asStateFlow()
    private val lastPreviewCaptureMs = ConcurrentHashMap<Int, Long>()

    private val mainExecutor = Executor { runnable ->
        scope.launch(Dispatchers.Main.immediate) { runnable.run() }
    }

    @Volatile
    private var lastRendererRecoveryLogMs: Long = 0L
    private val totalRecoveryCount = AtomicInteger(0)
    private val rotationCounter = AtomicInteger(0)
    private val engagedCounter = AtomicInteger(0)
    private val bouncedCounter = AtomicInteger(0)
    private val videoViewsCounter = AtomicInteger(0)

    fun registerBackgroundHost(container: FrameLayout) {
        backgroundHost = container
        activeWebViews.forEach { (slotIdx, webView) ->
            if (slotIdx != inspectedSlotIndex && webView.parent != container) {
                webView.visibility = View.VISIBLE
                reparentWebView(webView, container)
            }
        }
    }

    fun attachInspectorHost(slotIndex: Int, container: FrameLayout) {
        inspectedSlotIndex = slotIndex
        inspectorHost = container
        val webView = activeWebViews[slotIndex] ?: return
        if (webView.parent !== container) {
            webView.visibility = View.VISIBLE
            webView.onResume()
            webView.resumeTimers()
            reparentWebView(webView, container)
        }
    }

    fun detachInspectorHost(slotIndex: Int) {
        if (inspectedSlotIndex == slotIndex) {
            inspectedSlotIndex = null
        }
        inspectorHost = null
        val webView = activeWebViews[slotIndex] ?: return
        val bg = backgroundHost ?: return
        if (webView.parent !== bg) {
            webView.visibility = View.VISIBLE
            reparentWebView(webView, bg)
        }
    }

    fun reloadSlot(slotIndex: Int) {
        val webView = activeWebViews[slotIndex] ?: return
        updateProfile(slotIndex) { it.copy(lastError = null, loadProgress = 5) }
        webView.reload()
    }

    fun startAutomation(
        targetUrls: List<String>,
        videoUrls: List<String> = emptyList(),
        targetVideoViews: Int = 0,
        videoWatchDurationMinutes: Int = 3,
        profileCount: Int,
        liveProxies: List<ProxyEntity>,
        customCookies: List<CustomCookie> = emptyList(),
        trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH,
        proxyPoolMode: ProxyPoolMode = ProxyPoolMode.ROTATING,
        allowDirectFallback: Boolean = true,
        targetBounceRateTenths: Int = 200,
        avgSessionDurationMinutes: Int = 3,
        autoUtmEnabled: Boolean = true,
        onSingleProxyUsed: (proxyId: Long, exitIp: String?) -> Unit = { _, _ -> }
    ) {
        stopAutomation(clearProxyAsync = false)

        val cleanedWebsiteUrls = targetUrls.map { normalizeUrl(it) }.filter { it.contains('.') }
        val cleanedVideoUrls = videoUrls.map { normalizeUrl(it) }.filter { it.contains('.') }
        val cleanedUrls = (cleanedWebsiteUrls + cleanedVideoUrls).distinct()
        if (cleanedUrls.isEmpty()) return
        activeVideoUrls = cleanedVideoUrls.map { it.trim().trimEnd('/').lowercase() }.toSet()
        activeTargetVideoViews = if (cleanedVideoUrls.isNotEmpty()) targetVideoViews.coerceIn(0, 1_000_000) else 0
        activeVideoWatchDurationMinutes = videoWatchDurationMinutes.coerceIn(1, 30)
        latestLiveProxies = liveProxies
        activeCustomCookies = customCookies
        activeTrafficSource = trafficSource
        activeProxyPoolMode = proxyPoolMode
        activeAllowDirectFallback = allowDirectFallback
        activeTargetBounceRateTenths = targetBounceRateTenths.coerceIn(0, 400)
        activeAvgSessionDurationMinutes = avgSessionDurationMinutes.coerceIn(1, 10)
        activeAutoUtmEnabled = autoUtmEnabled
        onSingleProxyUsedCallback = onSingleProxyUsed
        directSessionIp = null

        masterJob = scope.launch {
            totalRecoveryCount.set(0)
            rotationCounter.set(0)
            engagedCounter.set(0)
            bouncedCounter.set(0)
            videoViewsCounter.set(0)
            synchronized(pacingLock) {
                plannedSessionsCount = 0
                plannedBouncesCount = 0
                lastBounceSequenceIndex = -10
            }
            activeSlotIps.clear()
            activeSlotProxyIds.clear()
            sessionUsedIps.clear()
            verifiedProxyIps.clear()
            consumedSingleProxyIds.clear()
            consumedSingleProxyKeys.clear()
            localProxyServer.strictSingleMode = (proxyPoolMode == ProxyPoolMode.SINGLE)

            val explorerTargetCount = ((profileCount * 2) / 5).coerceAtLeast(1)
            val explorerSlots = (1..profileCount).shuffled().take(explorerTargetCount).toSet()

            val targetEngStr = String.format(java.util.Locale.US, "%.1f", (1000 - activeTargetBounceRateTenths) / 10.0)
            val targetBounceStr = String.format(java.util.Locale.US, "%.1f", activeTargetBounceRateTenths / 10.0)
            addLog(
                "Launching $profileCount browsers ($explorerTargetCount Article Explorers) • " +
                    "Target: $targetEngStr% Eng / $targetBounceStr% Bounce • Mode: ${proxyPoolMode.label} • Source: ${trafficSource.label}" +
                    if (customCookies.isNotEmpty()) " • ${customCookies.size} cookies" else ""
            )

            if (liveProxies.isEmpty()) {
                directSessionIp = ProxyChecker.checkDirectExitIp()
            }

            val rawProfiles = coroutineScope {
                (1..profileCount).map { slotIdx ->
                    async {
                        if (slotIdx > 1 && liveProxies.isNotEmpty()) {
                            delay((slotIdx - 1) * 140L)
                        }
                        val (assignedProxy, exitIp) = if (liveProxies.isNotEmpty()) {
                            resolveUniqueProxyAndIp(slotIdx, liveProxies, previousIp = null, previousProxyId = null)
                        } else {
                            null to directSessionIp
                        }
                        if (proxyPoolMode == ProxyPoolMode.SINGLE && assignedProxy == null) {
                            return@async null
                        }
                        val resolvedExitIp = exitIp ?: if (assignedProxy == null) {
                            directSessionIp ?: ProxyChecker.checkDirectExitIp().also { directSessionIp = it }
                        } else {
                            null
                        }
                        val ipGeo = resolvedExitIp?.let {
                            ProxyChecker.lookupIpGeo(
                                ip = it,
                                countryHint = ProxyChecker.parseCountryHintFromUsername(assignedProxy?.username)
                            )
                        }
                        buildFreshProfile(
                            slotIdx = slotIdx,
                            generation = 1,
                            isArticleExplorer = slotIdx in explorerSlots,
                            cleanedUrls = cleanedUrls,
                            assignedProxy = assignedProxy,
                            exitIp = resolvedExitIp,
                            ipGeo = ipGeo,
                            cookieCount = customCookies.size,
                            trafficSource = trafficSource
                        )
                    }
                }.awaitAll()
            }

            val initialProfiles = rawProfiles.filterNotNull()
            if (initialProfiles.isEmpty()) {
                addLog(
                    "No unused live Single Proxies left (all moved to Used section).",
                    isWarning = true
                )
                _sessionState.update {
                    it.copy(
                        isRunning = false,
                        proxyPoolMode = proxyPoolMode,
                        profiles = emptyList()
                    )
                }
                return@launch
            }

            if (proxyPoolMode == ProxyPoolMode.SINGLE && initialProfiles.size < profileCount) {
                addLog(
                    "Launched ${initialProfiles.size}/$profileCount browsers (only ${initialProfiles.size} unused Single Proxies available)",
                    isWarning = true
                )
            }

            // Configure and await local proxy tunnel BEFORE launching any WebView
            val activeAssignedProxies = initialProfiles.mapNotNull { it.assignedProxy }
            val usingTunnel = activeAssignedProxies.isNotEmpty()
            val tunnelPort: Int? = if (usingTunnel) {
                val port = withContext(Dispatchers.IO) {
                    val portNum = localProxyServer.start()
                    val poolForTable = if (proxyPoolMode == ProxyPoolMode.SINGLE) {
                        enrichProxiesWithVerifiedIps(activeAssignedProxies)
                    } else {
                        enrichProxiesWithVerifiedIps(liveProxies).shuffled()
                    }
                    val uaMap = initialProfiles.mapNotNull { p ->
                        p.assignedProxy?.let { p.fingerprint.userAgent to it }
                    }.toMap()
                    localProxyServer.updateRoutingTable(poolForTable, uaMap)
                    initialProfiles.forEach { p ->
                        configureSlotProxyClient(p.index, p.assignedProxy)
                    }
                    portNum
                }
                applyWebViewProxyOverride("127.0.0.1:$port")
                addLog("Proxy tunnel active on 127.0.0.1:$port (${activeAssignedProxies.size} active ${proxyPoolMode.label})")
                port
            } else {
                clearWebViewProxyOverride()
                addLog(
                    "Running in Direct mode (no live proxies — add & check proxies for separate IPs)",
                    isWarning = true
                )
                null
            }

            clearAndIsolateNativeStorage()

            val summaryUrl = when {
                cleanedVideoUrls.isEmpty() && cleanedWebsiteUrls.size == 1 -> cleanedWebsiteUrls.first()
                cleanedVideoUrls.isEmpty() -> "${cleanedWebsiteUrls.size} random links"
                cleanedWebsiteUrls.isEmpty() && cleanedVideoUrls.size == 1 -> "Video: ${cleanedVideoUrls.first()}"
                cleanedWebsiteUrls.isEmpty() -> "${cleanedVideoUrls.size} video links"
                else -> "${cleanedWebsiteUrls.size} web • ${cleanedVideoUrls.size} video"
            }

            _sessionState.update {
                it.copy(
                    isRunning = true,
                    currentCycle = 1,
                    totalRotations = 0,
                    targetUrl = summaryUrl,
                    profileCount = initialProfiles.size,
                    activeCookiesCount = customCookies.size,
                    trafficSource = trafficSource,
                    proxyPoolMode = proxyPoolMode,
                    usingProxyTunnel = usingTunnel,
                    localTunnelPort = tunnelPort,
                    targetBounceRateTenths = activeTargetBounceRateTenths,
                    avgSessionDurationMinutes = activeAvgSessionDurationMinutes,
                    engagedSessionsCount = 0,
                    bouncedSessionsCount = 0,
                    targetVideoViews = activeTargetVideoViews,
                    videoViewsCompleted = 0,
                    videoWatchDurationMinutes = activeVideoWatchDurationMinutes,
                    profiles = initialProfiles
                )
            }

            // Launch each slot as its own independent self-rotating worker with gentle memory stagger
            initialProfiles.forEachIndexed { idx, firstProfile ->
                launch {
                    if (idx > 0) delay(idx * 700L)
                    runIndependentSlotLoop(
                        slotIdx = firstProfile.index,
                        initialProfile = firstProfile,
                        isArticleExplorer = firstProfile.isArticleExplorer,
                        cleanedUrls = cleanedUrls,
                        liveProxies = liveProxies
                    )
                }
            }
        }
    }

    fun stopAutomation(clearProxyAsync: Boolean = true) {
        masterJob?.cancel()
        masterJob = null
        destroyAllWebViews()
        slotHttpClients.values.forEach { client -> runCatching { client.connectionPool.evictAll() } }
        slotHttpClients.clear()
        profileAnalyticsCookies.clear()
        activeSlotIps.clear()
        activeSlotProxyIds.clear()
        sessionUsedIps.clear()
        verifiedProxyIps.clear()
        slotIpVerifiedUnique.clear()
        consumedSingleProxyIds.clear()
        consumedSingleProxyKeys.clear()
        onSingleProxyUsedCallback = null
        localProxyServer.strictSingleMode = false
        localProxyServer.stop()
        if (clearProxyAsync) {
            scope.launch {
                clearWebViewProxyOverride()
            }
        }
        inspectedSlotIndex = null
        lastPreviewCaptureMs.clear()
        _slotPreviews.value = emptyMap()
        _sessionState.update {
            it.copy(
                isRunning = false,
                usingProxyTunnel = false,
                localTunnelPort = null,
                profiles = emptyList()
            )
        }
        addLog("Automation stopped and all browser instances closed")
    }

    /**
     * Forces an immediate IP rotation + browser page refresh for a specific browser slot.
     */
    fun refreshBrowserWithNewIp(slotIdx: Int) {
        if (masterJob?.isActive != true) return
        val liveProxies = latestLiveProxies
        val current = _sessionState.value.profiles.firstOrNull { it.index == slotIdx } ?: return
        scope.launch {
            val previousIp = current.currentExitIp
            val previousProxyId = current.assignedProxy?.id
            updateProfile(slotIdx) { it.copy(phase = BrowserPhase.CHANGING_IP) }
            val (newProxy, newIp) = resolveUniqueProxyAndIp(
                slotIdx = slotIdx,
                liveProxies = liveProxies,
                previousIp = previousIp,
                previousProxyId = previousProxyId
            )
            if (activeProxyPoolMode == ProxyPoolMode.SINGLE && newProxy == null) {
                updateProfile(slotIdx) { it.copy(phase = current.phase) }
                addLog("Browser #$slotIdx: no unused Single Proxies remaining", isWarning = true)
                return@launch
            }
            val resolvedProxy = newProxy ?: current.assignedProxy
            val resolvedIp = newIp ?: current.currentExitIp
            val hintCc = ProxyChecker.parseCountryHintFromUsername(resolvedProxy?.username)
            val newGeo = resolvedIp?.let { ProxyChecker.lookupIpGeo(it, hintCc) } ?: current.ipGeoInfo
            val resolvedCc = newGeo?.countryCode ?: hintCc ?: current.fingerprint.countryCode
            val resolvedTz = newGeo?.timezone?.takeIf { it.isNotBlank() }
                ?: resolvedCc?.let { ProxyChecker.defaultTimezoneForCountry(it) }
                ?: current.fingerprint.timezone
            val resolvedOffset = newGeo?.timezoneOffsetMinutes
                ?: (-java.util.TimeZone.getTimeZone(resolvedTz).getOffset(System.currentTimeMillis()) / 60000)
            val resolvedLang = resolvedCc?.let { ProxyChecker.localeForCountryCode(it) } ?: current.fingerprint.language
            val updatedFp = current.fingerprint.copy(
                timezone = resolvedTz,
                timezoneOffsetMinutes = resolvedOffset,
                language = resolvedLang,
                countryCode = resolvedCc
            )
            withContext(Dispatchers.IO) {
                configureSlotProxyClient(slotIdx, resolvedProxy)
            }
            val updatedProfile = current.copy(
                assignedProxy = resolvedProxy,
                currentExitIp = resolvedIp,
                ipGeoInfo = newGeo,
                fingerprint = updatedFp,
                phase = BrowserPhase.LOADING,
                lastError = null,
                loadProgress = 0
            )
            updateProfile(slotIdx) { updatedProfile }
            refreshTunnelRoutingTable(liveProxies)
            if (activeWebViews.containsKey(slotIdx)) {
                destroySlotWebView(slotIdx)
                withContext(Dispatchers.IO) {
                    configureSlotProxyClient(slotIdx, resolvedProxy)
                }
                createAndLaunchWebView(updatedProfile, current.currentUrl)
                val badge = newGeo?.summaryBadge?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                addLog("Browser #$slotIdx refreshed with IP ${resolvedIp ?: "Direct"}$badge")
            }
        }
    }

    /**
     * Updates active cookies and injects them immediately into all live running browsers.
     */
    fun updateLiveCookies(cookies: List<CustomCookie>) {
        activeCustomCookies = cookies
        _sessionState.update { state ->
            state.copy(
                activeCookiesCount = cookies.size,
                profiles = state.profiles.map { it.copy(customCookieCount = cookies.size) }
            )
        }
        if (masterJob?.isActive == true && cookies.isNotEmpty()) {
            val js = FingerprintGenerator.buildLiveCookieInjectJs(cookies)
            activeWebViews.values.forEach { webView ->
                webView.evaluateJavascript(js, null)
            }
            addLog("Injected ${cookies.size} cookie(s) into ${activeWebViews.size} running browsers")
        }
    }

    fun injectCookiesIntoSlot(slotIdx: Int, cookies: List<CustomCookie>) {
        if (cookies.isEmpty()) return
        val webView = activeWebViews[slotIdx] ?: return
        val js = FingerprintGenerator.buildLiveCookieInjectJs(cookies)
        webView.evaluateJavascript(js, null)
        updateProfile(slotIdx) { it.copy(customCookieCount = it.customCookieCount + cookies.size) }
        addLog("Injected ${cookies.size} cookie(s) into Browser #$slotIdx")
    }

    suspend fun readSlotCookies(slotIdx: Int): String {
        val webView = activeWebViews[slotIdx] ?: return ""
        return suspendCancellableCoroutine { cont ->
            webView.evaluateJavascript("(function(){ try { return document.cookie || ''; } catch(e){ return ''; } })();") { raw ->
                val cleaned = raw?.trim()?.removeSurrounding("\"")
                    ?.replace("\\\"", "\"")
                    ?: ""
                if (cont.isActive) cont.resume(cleaned)
            }
        }
    }

    private fun buildFreshProfile(
        slotIdx: Int,
        generation: Int,
        isArticleExplorer: Boolean,
        cleanedUrls: List<String>,
        assignedProxy: ProxyEntity?,
        exitIp: String?,
        ipGeo: IpGeoInfo? = null,
        cookieCount: Int = activeCustomCookies.size,
        trafficSource: TrafficSource = activeTrafficSource,
        excludeUserAgent: String? = null
    ): BrowserProfileState {
        val hintCc = ipGeo?.countryCode ?: ProxyChecker.parseCountryHintFromUsername(assignedProxy?.username)
        val resolvedTz = ipGeo?.timezone?.takeIf { it.isNotBlank() }
            ?: hintCc?.let { ProxyChecker.defaultTimezoneForCountry(it) }
            ?: "America/New_York"
        val resolvedOffset = ipGeo?.timezoneOffsetMinutes
            ?: (-java.util.TimeZone.getTimeZone(resolvedTz).getOffset(System.currentTimeMillis()) / 60000)
        val fp = FingerprintGenerator.generate(
            cycleNumber = generation,
            profileIndex = slotIdx,
            excludeUserAgent = excludeUserAgent,
            preferredLanguage = hintCc?.let { ProxyChecker.localeForCountryCode(it) },
            timezone = resolvedTz,
            timezoneOffsetMinutes = resolvedOffset,
            countryCode = hintCc
        )
        val rawChosenUrl = cleanedUrls.random()
        val isVideo = isVideoSessionUrl(rawChosenUrl, activeVideoUrls)
        val chosenUrl = if (activeAutoUtmEnabled && !isVideo) {
            trafficSource.appendUtmParamsIfMissing(rawChosenUrl)
        } else {
            rawChosenUrl
        }
        val isBounceSession = synchronized(pacingLock) {
            val bounceDecision = decideIsBounceSession(
                targetBounceRateTenths = activeTargetBounceRateTenths,
                totalSoFar = plannedSessionsCount,
                bouncesSoFar = plannedBouncesCount,
                sessionsSinceLastBounce = plannedSessionsCount - lastBounceSequenceIndex,
                randomUnit = Random.nextDouble()
            )
            plannedSessionsCount++
            if (bounceDecision) {
                plannedBouncesCount++
                lastBounceSequenceIndex = plannedSessionsCount - 1
            }
            bounceDecision
        }
        val archetype = pickSessionArchetype(
            isBounceSession = isBounceSession,
            isArticleExplorer = isArticleExplorer,
            roll = Random.nextInt(100)
        )
        val initialWait = if (archetype.isBounce) {
            Random.nextInt(3, 7)
        } else {
            Random.nextInt(3, 9)
        }
        val scaledRange = scaledDurationRange(archetype, activeAvgSessionDurationMinutes)
        val scrollTotal = Random.nextInt(scaledRange.first, scaledRange.last + 1)
        return BrowserProfileState(
            id = fp.profileId,
            index = slotIdx,
            generation = generation,
            isArticleExplorer = isArticleExplorer && !archetype.isBounce && !isVideo,
            isVideoSession = isVideo,
            articleOpened = false,
            fingerprint = fp,
            assignedProxy = assignedProxy,
            currentExitIp = exitIp,
            ipGeoInfo = ipGeo,
            sessionArchetype = archetype,
            initialWaitSeconds = initialWait,
            pagesVisitedCount = 1,
            customCookieCount = cookieCount,
            trafficSource = trafficSource,
            phase = BrowserPhase.LOADING,
            phaseRemainingSeconds = initialWait,
            totalScrollSeconds = scrollTotal,
            scrollElapsedSeconds = 0,
            currentUrl = chosenUrl
        )
    }

    private fun enrichProxiesWithVerifiedIps(liveProxies: List<ProxyEntity>): List<ProxyEntity> {
        return liveProxies.map { p ->
            val knownIp = verifiedProxyIps[p.id]
            if (!knownIp.isNullOrBlank()) p.copy(exitIp = knownIp) else p
        }
    }

    private suspend fun resolveUniqueProxyAndIp(
        slotIdx: Int,
        liveProxies: List<ProxyEntity>,
        previousIp: String?,
        previousProxyId: Long? = null
    ): Pair<ProxyEntity?, String?> {
        if (liveProxies.isEmpty()) return null to null

        if (activeProxyPoolMode == ProxyPoolMode.SINGLE) {
            return claimNextUnusedSingleProxy(slotIdx, liveProxies)
        }

        var nonActiveFallback: Pair<ProxyEntity, String>? = null
        var lastResortFallback: Pair<ProxyEntity, String>? = null

        // Refresh up to 3 times if a duplicate or already-used IP is detected so every browser gets a fresh IP
        val maxRefreshRounds = 3
        val checksPerRound = (liveProxies.size * 2).coerceIn(3, 10)

        for (round in 1..maxRefreshRounds) {
            if (masterJob?.isActive != true) break

            val (usedIpsSnapshot, usedProxiesSnapshot, recentIpsSnapshot) = ipAllocationMutex.withLock {
                Triple(
                    activeSlotIps.filterKeys { it != slotIdx }.values.toSet(),
                    activeSlotProxyIds.filterKeys { it != slotIdx }.values.toSet(),
                    sessionUsedIps.toSet()
                )
            }

            // Build randomized candidate list rotated by slotIdx & round so parallel slots hit distinct proxies
            val tier1 = liveProxies.filter { p ->
                val knownIp = verifiedProxyIps[p.id] ?: p.exitIp
                p.id != previousProxyId &&
                    !usedProxiesSnapshot.contains(p.id) &&
                    (knownIp.isNullOrBlank() || (!usedIpsSnapshot.contains(knownIp) && !recentIpsSnapshot.contains(knownIp) && knownIp != previousIp))
            }.shuffled()
            val tier2 = liveProxies.filter { p ->
                val knownIp = verifiedProxyIps[p.id] ?: p.exitIp
                p !in tier1 &&
                    p.id != previousProxyId &&
                    (knownIp.isNullOrBlank() || (!usedIpsSnapshot.contains(knownIp) && knownIp != previousIp))
            }.shuffled()
            val tier3 = liveProxies.filter { p ->
                p !in tier1 && p !in tier2 && p.id != previousProxyId
            }.shuffled()
            val tier4 = liveProxies.filter { it.id == previousProxyId }
            val candidateOrder = (tier1 + tier2 + tier3 + tier4).distinctBy { it.id }
            val offset = if (candidateOrder.isNotEmpty()) ((slotIdx - 1 + round - 1) % candidateOrder.size) else 0

            var sawDuplicateInRound = false
            for (step in 0 until checksPerRound) {
                if (masterJob?.isActive != true) break
                val candidate = if (step < candidateOrder.size) {
                    candidateOrder[(step + offset) % candidateOrder.size]
                } else {
                    candidateOrder.random()
                }
                val result = ProxyChecker.checkProxy(candidate)
                val freshIp = result.exitIp

                if (result.isLive && !freshIp.isNullOrBlank()) {
                    verifiedProxyIps[candidate.id] = freshIp
                    val enrichedCandidate = candidate.copy(exitIp = freshIp)

                    val status = ipAllocationMutex.withLock {
                        val usedIpsNow = activeSlotIps.filterKeys { it != slotIdx }.values.toSet()
                        val usedProxiesNow = activeSlotProxyIds.filterKeys { it != slotIdx }.values.toSet()
                        val collidesActive = usedIpsNow.contains(freshIp)
                        val sameAsPrevIp = previousIp != null && freshIp == previousIp
                        val seenInSession = sessionUsedIps.contains(freshIp)
                        val proxyHeldByOther = liveProxies.size > usedProxiesNow.size && usedProxiesNow.contains(candidate.id)

                        when {
                            !collidesActive && !sameAsPrevIp && !seenInSession && !proxyHeldByOther -> {
                                activeSlotIps[slotIdx] = freshIp
                                activeSlotProxyIds[slotIdx] = candidate.id
                                sessionUsedIps.add(freshIp)
                                slotIpVerifiedUnique[slotIdx] = true
                                "CLAIMED"
                            }
                            !collidesActive && !sameAsPrevIp -> {
                                if (nonActiveFallback == null) {
                                    nonActiveFallback = enrichedCandidate to freshIp
                                }
                                "DUP_SESSION"
                            }
                            !collidesActive -> {
                                if (nonActiveFallback == null) {
                                    nonActiveFallback = enrichedCandidate to freshIp
                                }
                                "DUP_PREV"
                            }
                            else -> {
                                if (lastResortFallback == null ||
                                    (lastResortFallback?.first?.id == previousProxyId && candidate.id != previousProxyId)
                                ) {
                                    lastResortFallback = enrichedCandidate to freshIp
                                }
                                "DUP_ACTIVE"
                            }
                        }
                    }

                    if (status == "CLAIMED") {
                        return enrichedCandidate to freshIp
                    }
                    sawDuplicateInRound = true
                    addLog(
                        "Browser #$slotIdx IP $freshIp already used — refreshing IP ($round/$maxRefreshRounds)...",
                        isWarning = true
                    )
                }
            }

            if (sawDuplicateInRound && round < maxRefreshRounds) {
                // Brief pause before next refresh round so rotating/backconnect gateways issue a fresh IP
                delay(500L)
            }
        }

        // If all unique unseen IPs in a small static pool were cycled, reuse an IP NOT currently active on any other slot
        val nonActive = nonActiveFallback
        if (nonActive != null) {
            ipAllocationMutex.withLock {
                val activeOnly = activeSlotIps.filterKeys { it != slotIdx }.values.toSet()
                sessionUsedIps.retainAll(activeOnly)
                activeSlotIps[slotIdx] = nonActive.second
                activeSlotProxyIds[slotIdx] = nonActive.first.id
                sessionUsedIps.add(nonActive.second)
                slotIpVerifiedUnique[slotIdx] = true
            }
            addLog("Browser #$slotIdx refreshed unique active IP ${nonActive.second}")
            return nonActive.first to nonActive.second
        }

        // Last resort: every single proxy across 3 refresh rounds returned an IP already active on another slot
        val lastResort = lastResortFallback
        if (lastResort != null) {
            val collides = ipAllocationMutex.withLock {
                val usedNow = activeSlotIps.filterKeys { it != slotIdx }.values.toSet()
                val isDup = usedNow.contains(lastResort.second)
                activeSlotIps[slotIdx] = lastResort.second
                activeSlotProxyIds[slotIdx] = lastResort.first.id
                slotIpVerifiedUnique[slotIdx] = !isDup
                isDup
            }
            addLog(
                "Browser #$slotIdx IP ${lastResort.second} shared after 3x refresh (add more distinct proxies)",
                isWarning = collides
            )
            return lastResort.first to lastResort.second
        }

        slotIpVerifiedUnique[slotIdx] = false
        val randomProxy = (liveProxies.filter { it.id != previousProxyId }.randomOrNull() ?: liveProxies.random())
        return randomProxy to (verifiedProxyIps[randomProxy.id] ?: randomProxy.exitIp)
    }

    /**
     * Atomically claims ONE unused Single Proxy for a browser slot, checks it live,
     * immediately locks it into the Used section via callback, and NEVER reuses it.
     */
    private suspend fun claimNextUnusedSingleProxy(
        slotIdx: Int,
        singleProxiesPool: List<ProxyEntity>
    ): Pair<ProxyEntity?, String?> {
        val attemptedIds = HashSet<Long>()
        while (masterJob?.isActive == true) {
            val candidate = ipAllocationMutex.withLock {
                val next = selectNextUnusedSingleProxyCandidate(
                    pool = singleProxiesPool,
                    consumedIds = consumedSingleProxyIds,
                    attemptedIds = attemptedIds,
                    consumedKeys = consumedSingleProxyKeys
                )
                if (next != null) {
                    consumedSingleProxyIds.add(next.id)
                    consumedSingleProxyKeys.add(next.credentialKey)
                    attemptedIds.add(next.id)
                }
                next
            } ?: return null to null

            val result = ProxyChecker.checkProxy(candidate)
            val freshIp = result.exitIp
            if (result.isLive && !freshIp.isNullOrBlank()) {
                val enriched = candidate.copy(exitIp = freshIp, isUsed = true)
                ipAllocationMutex.withLock {
                    activeSlotIps[slotIdx] = freshIp
                    activeSlotProxyIds[slotIdx] = candidate.id
                    sessionUsedIps.add(freshIp)
                    slotIpVerifiedUnique[slotIdx] = true
                }
                onSingleProxyUsedCallback?.invoke(candidate.id, freshIp)
                addLog("Browser #$slotIdx claimed Single Proxy ${candidate.endpointDisplay} ($freshIp) -> moved to Used")
                return enriched to freshIp
            } else {
                // Proxy failed live verification before session started; release reservation so another proxy is tried
                ipAllocationMutex.withLock {
                    consumedSingleProxyIds.remove(candidate.id)
                    consumedSingleProxyKeys.remove(candidate.credentialKey)
                }
                addLog("Single Proxy ${candidate.endpointDisplay} failed check — trying next unused proxy", isWarning = true)
            }
        }
        return null to null
    }

    private fun refreshTunnelRoutingTable(liveProxies: List<ProxyEntity>) {
        if (liveProxies.isEmpty()) return
        val activeProfiles = _sessionState.value.profiles
        val poolForTable = if (activeProxyPoolMode == ProxyPoolMode.SINGLE) {
            enrichProxiesWithVerifiedIps(activeProfiles.mapNotNull { it.assignedProxy })
        } else {
            enrichProxiesWithVerifiedIps(liveProxies).shuffled()
        }
        val uaMap = activeProfiles.mapNotNull { p ->
            p.assignedProxy?.let { p.fingerprint.userAgent to it }
        }.toMap()
        localProxyServer.updateRoutingTable(poolForTable, uaMap)
    }

    private suspend fun runIndependentSlotLoop(
        slotIdx: Int,
        initialProfile: BrowserProfileState,
        isArticleExplorer: Boolean,
        cleanedUrls: List<String>,
        liveProxies: List<ProxyEntity>
    ) {
        var currentProfile = initialProfile
        var generation = 1
        var previousIp = currentProfile.currentExitIp
        var previousProxyId = currentProfile.assignedProxy?.id
        var previousUa: String? = currentProfile.fingerprint.userAgent

        while (scope.isActive && masterJob?.isActive == true) {
            slotProfileIds[slotIdx] = currentProfile.id
            createAndLaunchWebView(currentProfile, currentProfile.currentUrl)
            val geoSuffix = currentProfile.ipGeoInfo?.summaryBadge?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            addLog(
                "Browser #$slotIdx opened ${currentProfile.currentUrl} (${currentProfile.sessionArchetype.label}) • IP ${currentProfile.currentExitIp ?: "Direct"}$geoSuffix",
                isWarning = currentProfile.ipGeoInfo?.isHosting == true
            )

            // Execute randomized non-repetitive browser lifecycle
            runSingleProfileLifecycle(currentProfile)

            if (!scope.isActive || masterJob?.isActive != true) break
            if (hasReachedVideoViewTarget(videoViewsCounter.get(), activeTargetVideoViews)) break

            // Immediately close ONLY this browser & auto-start a fresh randomized profile without waiting on other browsers
            generation++
            val totalDone = rotationCounter.incrementAndGet()
            updateProfile(slotIdx) { it.copy(phase = BrowserPhase.COMPLETED, phaseRemainingSeconds = 0) }
            destroySlotWebView(slotIdx)
            activeSlotIps.remove(slotIdx)
            activeSlotProxyIds.remove(slotIdx)

            delay(Random.nextLong(350L, 950L))
            if (!scope.isActive || masterJob?.isActive != true) break
            if (hasReachedVideoViewTarget(videoViewsCounter.get(), activeTargetVideoViews)) break

            val (nextProxy, nextIp) = if (liveProxies.isNotEmpty()) {
                resolveUniqueProxyAndIp(slotIdx, liveProxies, previousIp, previousProxyId)
            } else {
                null to (directSessionIp ?: ProxyChecker.checkDirectExitIp().also { directSessionIp = it })
            }

            if (shouldCloseSlotWhenSingleExhausted(
                    proxyPoolMode = activeProxyPoolMode,
                    hadLiveProxies = liveProxies.isNotEmpty(),
                    nextProxy = nextProxy
                )
            ) {
                var remainingCount = 0
                _sessionState.update { state ->
                    val remaining = state.profiles.filterNot { it.index == slotIdx }
                    remainingCount = remaining.size
                    state.copy(
                        totalRotations = totalDone,
                        profileCount = remainingCount,
                        profiles = remaining
                    )
                }
                if (inspectedSlotIndex == slotIdx) {
                    inspectedSlotIndex = null
                }
                if (remainingCount > 0) {
                    refreshTunnelRoutingTable(liveProxies)
                }
                addLog(
                    "Browser #$slotIdx closed: no unused Single Proxies left ($remainingCount browser(s) still running)",
                    isWarning = true
                )
                if (remainingCount == 0) {
                    addLog("All Single Proxies used — stopping automation automatically", isWarning = true)
                    stopAutomation()
                }
                break
            }

            val resolvedNextIp = nextIp ?: if (nextProxy == null) {
                directSessionIp ?: ProxyChecker.checkDirectExitIp().also { directSessionIp = it }
            } else {
                null
            }
            val nextIpGeo = resolvedNextIp?.let {
                ProxyChecker.lookupIpGeo(
                    ip = it,
                    countryHint = ProxyChecker.parseCountryHintFromUsername(nextProxy?.username)
                )
            }

            val nextProfile = buildFreshProfile(
                slotIdx = slotIdx,
                generation = generation,
                isArticleExplorer = isArticleExplorer,
                cleanedUrls = cleanedUrls,
                assignedProxy = nextProxy,
                exitIp = resolvedNextIp,
                ipGeo = nextIpGeo,
                cookieCount = activeCustomCookies.size,
                trafficSource = activeTrafficSource,
                excludeUserAgent = previousUa
            )
            previousIp = nextProfile.currentExitIp
            previousProxyId = nextProfile.assignedProxy?.id
            previousUa = nextProfile.fingerprint.userAgent
            withContext(Dispatchers.IO) {
                configureSlotProxyClient(slotIdx, nextProfile.assignedProxy)
            }

            _sessionState.update { state ->
                state.copy(
                    totalRotations = totalDone,
                    profiles = state.profiles.map { p ->
                        if (p.index == slotIdx) nextProfile else p
                    }
                )
            }
            refreshTunnelRoutingTable(liveProxies)
            addLog("Browser #$slotIdx rotated -> Gen #$generation (${nextProfile.fingerprint.deviceId})")
            currentProfile = nextProfile
        }
    }

    private suspend fun waitForInitialPageSettle(
        slotIdx: Int,
        profileId: String,
        maxWaitMs: Long = 8500L,
        minProgress: Int = 90
    ) {
        val started = System.currentTimeMillis()
        while (scope.isActive && masterJob?.isActive == true && System.currentTimeMillis() - started < maxWaitMs) {
            val cur = _sessionState.value.profiles.firstOrNull { it.id == profileId } ?: return
            if (!cur.lastError.isNullOrBlank()) break
            if (cur.loadProgress >= minProgress) {
                delay(350L)
                break
            }
            delay(250L)
        }
        captureSlotPreview(slotIdx, force = true)
    }

    private fun flushAnalyticsEngagement(slotIdx: Int) {
        val webView = activeWebViews[slotIdx] ?: return
        val js = "try{if(typeof window.__ppFlushEngagementUnload==='function'){window.__ppFlushEngagementUnload();}}catch(e){}"
        runCatching { webView.evaluateJavascript(js, null) }
    }

    private fun setPageEngagementActive(slotIdx: Int, active: Boolean) {
        val webView = activeWebViews[slotIdx] ?: return
        val js = "try{if(typeof window.__ppSetEngagementActive==='function'){window.__ppSetEngagementActive($active);}}catch(e){}"
        runCatching { webView.evaluateJavascript(js, null) }
    }

    private data class VideoPlaybackSnapshot(
        val pageReady: Boolean = false,
        val found: Boolean = false,
        val playing: Boolean = false,
        val ended: Boolean = false,
        val playButtonVisible: Boolean = false,
        val playerFrameVisible: Boolean = false,
        val tapXNorm: Double = -1.0,
        val tapYNorm: Double = -1.0,
        val clickedPlay: Boolean = false,
        val currentTimeSec: Double = 0.0,
        val durationSec: Double = 0.0
    )

    private suspend fun dispatchTrustedTapOnWebView(
        slotIdx: Int,
        xNorm: Double,
        yNorm: Double
    ): Boolean {
        if (xNorm !in 0.02..0.98 || yNorm !in 0.02..0.98) return false
        val webView = activeWebViews[slotIdx] ?: return false
        val w = webView.width
        val h = webView.height
        if (w <= 40 || h <= 40) return false
        val px = (xNorm * w).toFloat().coerceIn(8f, (w - 8).toFloat())
        val py = (yNorm * h).toFloat().coerceIn(8f, (h - 8).toFloat())
        return runCatching {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, px, py, 0)
            webView.dispatchTouchEvent(down)
            down.recycle()
            delay(75L)
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, px, py, 0)
            webView.dispatchTouchEvent(up)
            up.recycle()
            true
        }.getOrDefault(false)
    }

    private suspend fun inspectAndEnsureVideoPlaying(
        slotIdx: Int,
        allowClickPlayButton: Boolean,
        preferNativePlayWhenNoButton: Boolean = true,
        scrollPlayerIntoView: Boolean = false
    ): VideoPlaybackSnapshot = withTimeoutOrNull(2500L) {
        suspendCancellableCoroutine { cont ->
            val webView = activeWebViews[slotIdx]
            if (webView == null) {
                if (cont.isActive) cont.resume(VideoPlaybackSnapshot())
                return@suspendCancellableCoroutine
            }
            val clickFlag = if (allowClickPlayButton) "true" else "false"
            val nativePlayFlag = if (preferNativePlayWhenNoButton) "true" else "false"
            val scrollFlag = if (scrollPlayerIntoView) "true" else "false"
            val js = """
                (function() {
                  try {
                    const pageReady = document.readyState === 'complete';
                    const isTrulyVisible = function(el) {
                      if (!el) return false;
                      const style = window.getComputedStyle(el);
                      if (!style || style.display === 'none' || style.visibility === 'hidden') return false;
                      if (parseFloat(style.opacity || '1') < 0.1) return false;
                      if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                      const r = el.getBoundingClientRect();
                      return r && r.width > 12 && r.height > 12;
                    };
                    const getCenterNorm = function(el) {
                      if (!el) return { x: -1, y: -1 };
                      const r = el.getBoundingClientRect();
                      const iw = window.innerWidth || document.documentElement.clientWidth || 1;
                      const ih = window.innerHeight || document.documentElement.clientHeight || 1;
                      if (!r || r.width <= 8 || r.height <= 8) return { x: -1, y: -1 };
                      const cx = (r.left + r.width / 2) / iw;
                      const cy = (r.top + r.height / 2) / ih;
                      return { x: cx, y: cy };
                    };
                    const findSafePlayButton = function() {
                      const selectors = [
                        '.big-play-button',
                        '.rmp-overlay-button',
                        '.video-play-button',
                        '.rumble-play-button',
                        'button[aria-label*="play" i]',
                        '[role="button"][aria-label*="play" i]',
                        'button[class*="play" i]',
                        'div[class*="big-play" i]',
                        'div[class*="play-button" i]'
                      ];
                      const badWords = /pause|playing|playlist|replay|autoplay|next|prev|share|like|follow|subscribe|comment|mute|volume|fullscreen|settings|speed|ad\b/i;
                      for (let s = 0; s < selectors.length; s++) {
                        const list = document.querySelectorAll(selectors[s]);
                        for (let i = 0; i < list.length; i++) {
                          const el = list[i];
                          if (!el || el.tagName === 'A' || el.closest('a')) continue;
                          if (!isTrulyVisible(el)) continue;
                          if (el.getAttribute('aria-pressed') === 'true') continue;
                          const dataState = (el.getAttribute('data-state') || '').toLowerCase();
                          if (dataState === 'playing' || dataState === 'pause') continue;
                          const label = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '') + ' ' + (el.className || '')).toString();
                          if (badWords.test(label)) continue;
                          return el;
                        }
                      }
                      return null;
                    };
                    const findPlayerContainer = function() {
                      const selectors = [
                        '#videoPlayer',
                        '.videoPlayer',
                        'iframe[src*="rumble.com/embed"]',
                        'iframe[src*="youtube.com/embed"]',
                        'iframe[src*="player.vimeo.com"]',
                        'div[id*="rumble" i]',
                        'div[class*="video-player" i]'
                      ];
                      for (let s = 0; s < selectors.length; s++) {
                        const el = document.querySelector(selectors[s]);
                        if (el && isTrulyVisible(el)) {
                          const r = el.getBoundingClientRect();
                          if (r && r.width >= 120 && r.height >= 80) return el;
                        }
                      }
                      return null;
                    };

                    const videos = Array.from(document.querySelectorAll('video'));
                    let main = null;
                    let bestScore = -1;
                    for (let i = 0; i < videos.length; i++) {
                      const v = videos[i];
                      const r = v.getBoundingClientRect();
                      const area = (r ? r.width * r.height : 0);
                      const dur = Number.isFinite(v.duration) && v.duration > 0 ? v.duration : 0;
                      const score = area + (dur * 10);
                      if (score > bestScore) {
                        bestScore = score;
                        main = v;
                      }
                    }

                    const playBtn = findSafePlayButton();
                    const playerFrame = findPlayerContainer();
                    const tapTarget = playBtn || main || playerFrame;
                    if ($scrollFlag && tapTarget && typeof tapTarget.scrollIntoView === 'function') {
                      try { tapTarget.scrollIntoView({ block: 'center', inline: 'center' }); } catch (eS) {}
                    }
                    const tapNorm = getCenterNorm(tapTarget);
                    const playBtnVisible = !!playBtn;
                    const playerFrameVisible = !!playerFrame;
                    let clickedPlay = false;

                    if (main) {
                      const dur = Number.isFinite(main.duration) && main.duration > 0 ? main.duration : 0;
                      const cur = Number.isFinite(main.currentTime) && main.currentTime >= 0 ? main.currentTime : 0;
                      const ended = !!main.ended;
                      const isPlaying = !main.paused && !ended;

                      if (!ended && !isPlaying) {
                        try { main.muted = true; } catch (eM) {}
                        try { main.playsInline = true; } catch (eP) {}
                        if ($clickFlag && pageReady && playBtnVisible) {
                          if (typeof playBtn.click === 'function') {
                            playBtn.click();
                            clickedPlay = true;
                          }
                        } else if ($nativePlayFlag && pageReady && !playBtnVisible && main.readyState >= 2) {
                          try {
                            const pr = main.play();
                            if (pr && typeof pr.catch === 'function') pr.catch(function(){});
                          } catch (ePlay) {}
                        }
                      }

                      return JSON.stringify({
                        pageReady: pageReady,
                        found: true,
                        playing: !main.paused && !ended,
                        ended: ended,
                        playButtonVisible: isPlaying ? false : playBtnVisible,
                        playerFrameVisible: playerFrameVisible,
                        tapXNorm: isPlaying ? -1 : tapNorm.x,
                        tapYNorm: isPlaying ? -1 : tapNorm.y,
                        clickedPlay: clickedPlay,
                        currentTime: cur,
                        duration: dur
                      });
                    }

                    if ($clickFlag && pageReady && playBtnVisible && typeof playBtn.click === 'function') {
                      playBtn.click();
                      clickedPlay = true;
                    }

                    return JSON.stringify({
                      pageReady: pageReady,
                      found: false,
                      playing: false,
                      ended: false,
                      playButtonVisible: playBtnVisible,
                      playerFrameVisible: playerFrameVisible,
                      tapXNorm: tapNorm.x,
                      tapYNorm: tapNorm.y,
                      clickedPlay: clickedPlay,
                      currentTime: 0,
                      duration: 0
                    });
                  } catch (e) {
                    return JSON.stringify({
                      pageReady: false,
                      found: false,
                      playing: false,
                      ended: false,
                      playButtonVisible: false,
                      playerFrameVisible: false,
                      tapXNorm: -1,
                      tapYNorm: -1,
                      clickedPlay: false,
                      currentTime: 0,
                      duration: 0
                    });
                  }
                })();
            """.trimIndent()
            runCatching {
                webView.evaluateJavascript(js) { raw ->
                    val parsed = runCatching {
                        val unwrapped = org.json.JSONTokener(raw ?: "{}").nextValue()
                        val obj = when (unwrapped) {
                            is String -> org.json.JSONObject(unwrapped)
                            is org.json.JSONObject -> unwrapped
                            else -> org.json.JSONObject()
                        }
                        VideoPlaybackSnapshot(
                            pageReady = obj.optBoolean("pageReady", false),
                            found = obj.optBoolean("found", false),
                            playing = obj.optBoolean("playing", false),
                            ended = obj.optBoolean("ended", false),
                            playButtonVisible = obj.optBoolean("playButtonVisible", false),
                            playerFrameVisible = obj.optBoolean("playerFrameVisible", false),
                            tapXNorm = obj.optDouble("tapXNorm", -1.0).takeIf { it.isFinite() } ?: -1.0,
                            tapYNorm = obj.optDouble("tapYNorm", -1.0).takeIf { it.isFinite() } ?: -1.0,
                            clickedPlay = obj.optBoolean("clickedPlay", false),
                            currentTimeSec = obj.optDouble("currentTime", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                            durationSec = obj.optDouble("duration", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                        )
                    }.getOrDefault(VideoPlaybackSnapshot())
                    if (cont.isActive) cont.resume(parsed)
                }
            }.onFailure {
                if (cont.isActive) cont.resume(VideoPlaybackSnapshot())
            }
        }
    } ?: VideoPlaybackSnapshot()

    /**
     * Pure scroll-only gesture for video sessions: smoothly scrolls up/down without dispatching
     * any touchstart/touchend/click events that could accidentally tap links, ads, or player controls.
     */
    private fun performScrollOnlyNoClick(slotIdx: Int, deltaY: Int) {
        val webView = activeWebViews[slotIdx] ?: return
        val js = """
            (function() {
              try {
                const maxY = Math.max(0, (document.documentElement.scrollHeight || document.body.scrollHeight || 0) - window.innerHeight);
                const curY = window.scrollY || window.pageYOffset || 0;
                let targetDelta = $deltaY;
                if (curY + targetDelta > maxY && maxY > 0) {
                  targetDelta = -Math.abs(targetDelta);
                } else if (curY + targetDelta < 0) {
                  targetDelta = Math.abs(targetDelta);
                }
                if (maxY > 20) {
                  window.scrollBy({ top: targetDelta, left: 0, behavior: 'smooth' });
                  window.dispatchEvent(new Event('scroll', { bubbles: true }));
                }
              } catch (e) {}
            })();
        """.trimIndent()
        runCatching { webView.evaluateJavascript(js, null) }
    }

    /**
     * Safely detects and accepts cookie-consent / GDPR banners on video pages without touching
     * video player controls, navigation links, ads, or reject/settings buttons.
     */
    private suspend fun tryAcceptCookieConsent(slotIdx: Int): Boolean = withTimeoutOrNull(1800L) {
        suspendCancellableCoroutine { cont ->
            val webView = activeWebViews[slotIdx]
            if (webView == null) {
                if (cont.isActive) cont.resume(false)
                return@suspendCancellableCoroutine
            }
            val js = """
                (function() {
                  try {
                    const isVisible = function(el) {
                      if (!el) return false;
                      const style = window.getComputedStyle(el);
                      if (!style || style.display === 'none' || style.visibility === 'hidden') return false;
                      if (parseFloat(style.opacity || '1') < 0.1) return false;
                      if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                      const r = el.getBoundingClientRect();
                      return r && r.width >= 24 && r.height >= 18;
                    };
                    const isInsidePlayer = function(el) {
                      return !!(el.closest && el.closest('#videoPlayer, .videoPlayer, video, .rmp-container, [class*="video-player" i]'));
                    };
                    const rejectWords = /reject|decline|deny|disagree|refuse|manage|setting|preference|customi[sz]e|option|more\s+info|learn\s+more|privacy|policy|necessary\s+only|essential\s+only|only\s+essential|save\s+preference|do\s+not\s+sell|opt\s*out/i;
                    const exactAcceptRegex = /^(accept(\s+all)?(\s+cookies?)?|i\s+accept|accept\s*(&|and)\s*continue|accept\s*(&|and)\s*close|agree(\s*(&|and)\s*(continue|close|proceed))?|agree\s+to\s+all|allow\s+all(\s+cookies?)?|allow\s+cookies?|i\s+agree|got\s+it|ok,?\s*got\s+it|continue\s+with\s+all|yes,?\s*i\s+accept|yes,?\s*i\s+agree|ok,?\s*accept(\s+all)?)$/i;
                    const bannerAcceptRegex = /(accept\s+all(\s+cookies?)?|accept\s+cookies?|allow\s+all(\s+cookies?)?|accept\s*(&|and)\s*continue|agree\s*(&|and)\s*close|agree\s+to\s+all|i\s+accept\s+cookies?)/i;

                    const clickCandidate = function(doc) {
                      if (!doc) return false;
                      const directSelectors = [
                        '#onetrust-accept-btn-handler',
                        '#CybotCookiebotDialogBodyLevelButtonLevelOptinAllowAll',
                        '#CybotCookiebotDialogBodyButtonAccept',
                        '.qc-cmp2-summary-buttons button[mode="primary"]',
                        'button#didomi-notice-agree-button',
                        'button.fc-cta-consent',
                        'button.fc-primary-button',
                        'button[data-testid*="accept-all" i]',
                        'button[data-testid*="cookie-accept" i]',
                        'button[id*="accept-cookie" i]',
                        'button[id*="cookie-accept" i]',
                        'button[id*="accept-all" i]',
                        'button[class*="accept-cookie" i]',
                        'button[class*="cookie-accept" i]',
                        'button[class*="consent-accept" i]',
                        'button[aria-label*="accept all" i]',
                        'button[aria-label*="accept cookies" i]',
                        '.cc-allow',
                        '.cc-btn.cc-allow'
                      ];
                      for (let i = 0; i < directSelectors.length; i++) {
                        const list = doc.querySelectorAll(directSelectors[i]);
                        for (let j = 0; j < list.length; j++) {
                          const el = list[j];
                          if (!el || el.getAttribute('data-pp-cookie-clicked') === '1') continue;
                          if (isInsidePlayer(el) || !isVisible(el)) continue;
                          const label = ((el.innerText || el.textContent || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '')).replace(/\s+/g, ' ').trim();
                          if (rejectWords.test(label)) continue;
                          el.setAttribute('data-pp-cookie-clicked', '1');
                          el.click();
                          return true;
                        }
                      }

                      const containerSelectors = [
                        '#rumble-cookie-banner',
                        '[id*="cookie" i]',
                        '[class*="cookie" i]',
                        '[id*="consent" i]',
                        '[class*="consent" i]',
                        '[id*="gdpr" i]',
                        '[class*="gdpr" i]',
                        '[id*="privacy-banner" i]',
                        '[role="dialog"]',
                        '[aria-modal="true"]'
                      ];
                      const containers = doc.querySelectorAll(containerSelectors.join(','));
                      for (let c = 0; c < containers.length; c++) {
                        const box = containers[c];
                        if (!box || isInsidePlayer(box) || !isVisible(box)) continue;
                        const boxText = ((box.innerText || box.textContent || '') + ' ' + (box.className || '') + ' ' + (box.id || '')).toString();
                        if (!/cookie|consent|gdpr|privacy|tracking|terms/i.test(boxText)) continue;
                        const buttons = box.querySelectorAll('button, [role="button"], input[type="button"], input[type="submit"], a');
                        for (let b = 0; b < buttons.length; b++) {
                          const el = buttons[b];
                          if (!el || el.getAttribute('data-pp-cookie-clicked') === '1') continue;
                          if (isInsidePlayer(el) || !isVisible(el)) continue;
                          const rawText = (el.innerText || el.textContent || el.value || '').replace(/\s+/g, ' ').trim();
                          const ariaText = (el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim();
                          const combined = (rawText + ' ' + ariaText).trim();
                          if (!combined || combined.length > 60) continue;
                          if (rejectWords.test(combined)) continue;
                          const matched = exactAcceptRegex.test(rawText) ||
                            exactAcceptRegex.test(ariaText) ||
                            (el.tagName !== 'A' && bannerAcceptRegex.test(combined));
                          if (matched) {
                            el.setAttribute('data-pp-cookie-clicked', '1');
                            el.click();
                            return true;
                          }
                        }
                      }
                      return false;
                    };

                    if (clickCandidate(document)) return '1';
                    const frames = document.querySelectorAll('iframe');
                    for (let f = 0; f < frames.length; f++) {
                      try {
                        const fDoc = frames[f].contentDocument || (frames[f].contentWindow && frames[f].contentWindow.document);
                        if (fDoc && clickCandidate(fDoc)) return '1';
                      } catch (eF) {}
                    }
                    return '0';
                  } catch (e) {
                    return '0';
                  }
                })();
            """.trimIndent()
            runCatching {
                webView.evaluateJavascript(js) { raw ->
                    val clicked = raw?.trim('"', ' ') == "1"
                    if (cont.isActive) cont.resume(clicked)
                }
            }.onFailure {
                if (cont.isActive) cont.resume(false)
            }
        }
    } ?: false

    private suspend fun runVideoWatchLifecycle(profile: BrowserProfileState) {
        val slotIdx = profile.index
        val profileId = profile.id
        val scrollUpChance = profile.sessionArchetype.scrollUpChance

        // 1. Wait until the video page finishes loading completely WITHOUT clicking anything early.
        waitForInitialPageSettle(
            slotIdx = slotIdx,
            profileId = profileId,
            maxWaitMs = 15_000L,
            minProgress = 100
        )
        if (!scope.isActive || masterJob?.isActive != true) return

        // Accept any cookie consent banner right after load so it cannot block the video player.
        if (tryAcceptCookieConsent(slotIdx)) {
            addLog("Video Player #$slotIdx accepted cookies")
            delay(650L)
            if (!scope.isActive || masterJob?.isActive != true) return
        }

        // 2. Poll gently (no clicks on video) until Play button or video player frame is visibly ready (or already playing).
        var snapshot = VideoPlaybackSnapshot()
        val waitForPlayStartMs = System.currentTimeMillis()
        var waitSeconds = 0
        while (scope.isActive && masterJob?.isActive == true &&
            System.currentTimeMillis() - waitForPlayStartMs < 18_000L
        ) {
            if (waitSeconds % 2 == 1 && tryAcceptCookieConsent(slotIdx)) {
                addLog("Video Player #$slotIdx accepted cookies")
                delay(500L)
            }
            snapshot = inspectAndEnsureVideoPlaying(
                slotIdx = slotIdx,
                allowClickPlayButton = false,
                preferNativePlayWhenNoButton = false,
                scrollPlayerIntoView = (waitSeconds == 0)
            )
            updateProfileById(profileId) {
                it.copy(
                    phase = BrowserPhase.WAITING_10S,
                    phaseRemainingSeconds = (18 - waitSeconds).coerceAtLeast(1)
                )
            }
            if (shouldTriggerInitialPlayClick(
                    pageReady = snapshot.pageReady,
                    videoPlaying = snapshot.playing,
                    videoEnded = snapshot.ended,
                    playButtonVisible = snapshot.playButtonVisible
                ) || snapshot.playing || snapshot.ended || (snapshot.pageReady && (snapshot.found || snapshot.playerFrameVisible))
            ) {
                break
            }
            if (waitSeconds % 2 == 0) captureSlotPreview(slotIdx)
            delay(750L)
            waitSeconds++
        }
        if (!scope.isActive || masterJob?.isActive != true) return

        // 3. Play ONCE, then verify once whether playback started. Never loop play/pause toggles.
        var playbackLocked = snapshot.playing || snapshot.ended
        if (!playbackLocked) {
            if (tryAcceptCookieConsent(slotIdx)) {
                addLog("Video Player #$slotIdx accepted cookies")
                delay(500L)
                if (!scope.isActive || masterJob?.isActive != true) return
            }
            delay(700L)
            if (!scope.isActive || masterJob?.isActive != true) return
            snapshot = inspectAndEnsureVideoPlaying(
                slotIdx = slotIdx,
                allowClickPlayButton = false,
                preferNativePlayWhenNoButton = false,
                scrollPlayerIntoView = true
            )
            delay(250L)
            val preTapTimeSec = snapshot.currentTimeSec

            // Re-check playing state right before tapping so we never tap an already auto-playing video into pause.
            if (!snapshot.playing && !snapshot.ended) {
                val tapped = if (snapshot.tapXNorm in 0.02..0.98 && snapshot.tapYNorm in 0.02..0.98) {
                    dispatchTrustedTapOnWebView(slotIdx, snapshot.tapXNorm, snapshot.tapYNorm)
                } else {
                    false
                }
                if (tapped) {
                    addLog("Video Player #$slotIdx tapped Play once")
                } else {
                    snapshot = inspectAndEnsureVideoPlaying(
                        slotIdx = slotIdx,
                        allowClickPlayButton = true,
                        preferNativePlayWhenNoButton = true
                    )
                    if (snapshot.clickedPlay) {
                        addLog("Video Player #$slotIdx clicked Play once")
                    }
                }

                // Wait for buffering / playback to start, then check ONCE.
                delay(3_500L)
                if (!scope.isActive || masterJob?.isActive != true) return
                val checkSnap = inspectAndEnsureVideoPlaying(
                    slotIdx = slotIdx,
                    allowClickPlayButton = false,
                    preferNativePlayWhenNoButton = false
                )
                val timeAdvancing = checkSnap.currentTimeSec > preTapTimeSec + 0.15
                snapshot = checkSnap

                if (checkSnap.playing || timeAdvancing || checkSnap.ended) {
                    addLog("Video Player #$slotIdx verified playing")
                } else if (shouldRetryVideoPlayAfterCheck(
                        alreadyRetried = false,
                        videoPlaying = checkSnap.playing,
                        videoEnded = checkSnap.ended,
                        timeAdvancing = timeAdvancing,
                        videoElementFound = checkSnap.found,
                        pageReady = checkSnap.pageReady
                    )
                ) {
                    // At most ONE retry, only when a real <video> element is provably still paused.
                    if (tryAcceptCookieConsent(slotIdx)) {
                        addLog("Video Player #$slotIdx accepted cookies")
                        delay(500L)
                    }
                    val retrySnap = inspectAndEnsureVideoPlaying(
                        slotIdx = slotIdx,
                        allowClickPlayButton = false,
                        preferNativePlayWhenNoButton = false
                    )
                    if (!retrySnap.playing && !retrySnap.ended) {
                        if (retrySnap.playButtonVisible && retrySnap.tapXNorm in 0.02..0.98 && retrySnap.tapYNorm in 0.02..0.98) {
                            dispatchTrustedTapOnWebView(slotIdx, retrySnap.tapXNorm, retrySnap.tapYNorm)
                        } else {
                            inspectAndEnsureVideoPlaying(
                                slotIdx = slotIdx,
                                allowClickPlayButton = false,
                                preferNativePlayWhenNoButton = true
                            )
                        }
                        addLog("Video Player #$slotIdx single play retry executed")
                        delay(3_000L)
                        snapshot = inspectAndEnsureVideoPlaying(
                            slotIdx = slotIdx,
                            allowClickPlayButton = false,
                            preferNativePlayWhenNoButton = false
                        )
                    } else {
                        snapshot = retrySnap
                    }
                }
            }
            captureSlotPreview(slotIdx)
            playbackLocked = true
        }

        // 4. Watch for the exact selected Video Browser Timer with scroll-only behavior.
        //    Playback is locked — NEVER click/tap/toggle Play again for the rest of the session.
        var elapsedMs = 0L
        var lastCookieCheckMs = 0L
        var lastScrollMs = 0L
        var nextScrollGapMs = Random.nextLong(3_500L, 8_500L)

        while (scope.isActive && masterJob?.isActive == true) {
            if (playbackLocked && elapsedMs - lastCookieCheckMs >= 6_000L) {
                lastCookieCheckMs = elapsedMs
                if (tryAcceptCookieConsent(slotIdx)) {
                    addLog("Video Player #$slotIdx accepted cookies")
                }
            }

            if (shouldFinishVideoTimer(
                    elapsedMs = elapsedMs,
                    timerMinutes = activeVideoWatchDurationMinutes
                )
            ) {
                break
            }

            val videoTimerTotalMs = activeVideoWatchDurationMinutes.coerceIn(1, 30) * 60_000L
            val remainingSec = ((videoTimerTotalMs - elapsedMs) / 1000L).toInt().coerceAtLeast(0)
            val displayTotalSec = (videoTimerTotalMs / 1000L).toInt().coerceAtLeast(1)

            if (elapsedMs - lastScrollMs >= nextScrollGapMs) {
                lastScrollMs = elapsedMs
                nextScrollGapMs = Random.nextLong(4_000L, 11_000L)
                val isScrollUp = Random.nextInt(100) < scrollUpChance
                val delta = if (isScrollUp) -Random.nextInt(70, 240) else Random.nextInt(90, 320)
                performScrollOnlyNoClick(slotIdx, delta)
                updateProfileById(profileId) {
                    it.copy(
                        phase = BrowserPhase.SCROLLING,
                        scrollDirection = if (isScrollUp) "Up" else "Down",
                        scrollElapsedSeconds = (elapsedMs / 1000L).toInt(),
                        totalScrollSeconds = displayTotalSec,
                        phaseRemainingSeconds = remainingSec
                    )
                }
                captureSlotPreview(slotIdx)
            } else {
                updateProfileById(profileId) {
                    it.copy(
                        phase = BrowserPhase.PAUSED,
                        scrollElapsedSeconds = (elapsedMs / 1000L).toInt(),
                        totalScrollSeconds = displayTotalSec,
                        phaseRemainingSeconds = remainingSec
                    )
                }
            }

            delay(1000L)
            elapsedMs += 1000L
        }

        if (scope.isActive && masterJob?.isActive == true) {
            flushAnalyticsEngagement(slotIdx)
            delay(750L)
            val engagedTotal = engagedCounter.incrementAndGet()
            _sessionState.update { it.copy(engagedSessionsCount = engagedTotal) }
            val completedViews = videoViewsCounter.incrementAndGet()
            _sessionState.update { it.copy(videoViewsCompleted = completedViews) }
            if (hasReachedVideoViewTarget(completedViews, activeTargetVideoViews)) {
                if (completedViews == activeTargetVideoViews) {
                    addLog("Target video views reached ($completedViews/$activeTargetVideoViews) — stopping automation automatically")
                    stopAutomation()
                }
                return
            }
        }
    }

    private suspend fun runSingleProfileLifecycle(profile: BrowserProfileState) {
        val slotIdx = profile.index
        val profileId = profile.id
        val isBounce = profile.sessionArchetype.isBounce

        // Wait for page & GA4 tag to fire page_view; keep bounce sessions strictly under GA4's 10s threshold
        waitForInitialPageSettle(
            slotIdx = slotIdx,
            profileId = profileId,
            maxWaitMs = if (isBounce && !profile.isVideoSession) 4200L else 8500L,
            minProgress = if (isBounce && !profile.isVideoSession) 75 else 90
        )
        if (!scope.isActive || masterJob?.isActive != true) return

        // Duplicate IP safety re-check after page launch (Rotating pool only)
        val myIp = _sessionState.value.profiles.firstOrNull { it.id == profileId }?.currentExitIp
        if (activeProxyPoolMode == ProxyPoolMode.ROTATING && !myIp.isNullOrBlank() && slotIpVerifiedUnique[slotIdx] == true) {
            val duplicateExists = activeSlotIps.any { (otherSlot, otherIp) ->
                otherSlot != slotIdx && otherIp == myIp
            }
            if (duplicateExists) {
                addLog("Browser #$slotIdx detected shared IP ($myIp) -> refreshing with new IP", isWarning = true)
                refreshBrowserWithNewIp(slotIdx)
            }
        }

        // Video sessions: click Play on load, watch the full video, scroll only (never click links/other controls)
        if (profile.isVideoSession) {
            runVideoWatchLifecycle(profile)
            return
        }

        // Quick Bounce (~20% default): single-page glance strictly under 10s so GA4 records it as a natural bounce
        if (isBounce) {
            val bounceSec = profile.initialWaitSeconds.coerceIn(2, 4)
            var didPeek = false
            for (sec in bounceSec downTo 1) {
                if (!scope.isActive || masterJob?.isActive != true) return
                updateProfileById(profileId) {
                    it.copy(phase = BrowserPhase.WAITING_10S, phaseRemainingSeconds = sec)
                }
                if (!didPeek && sec == bounceSec / 2 && Random.nextInt(100) < 50) {
                    didPeek = true
                    performSmoothHumanScroll(slotIdx, Random.nextInt(80, 200), profile.fingerprint.isMobile)
                }
                if (sec % 2 == 0) captureSlotPreview(slotIdx)
                delay(1000L)
            }
            val bouncedTotal = bouncedCounter.incrementAndGet()
            _sessionState.update { it.copy(bouncedSessionsCount = bouncedTotal) }
            addLog("Browser #$slotIdx natural Quick Bounce (${bounceSec}s post-load, 1p)")
            return
        }

        // Engaged Session: initial reading dwell + realistic scroll/pauses + optional multi-page hops
        val initWait = profile.initialWaitSeconds.coerceIn(3, 9)
        for (sec in initWait downTo 1) {
            if (!scope.isActive || masterJob?.isActive != true) return
            updateProfileById(profileId) {
                it.copy(phase = BrowserPhase.WAITING_10S, phaseRemainingSeconds = sec)
            }
            if (sec % 2 == 0) {
                captureSlotPreview(slotIdx)
            }
            delay(1000L)
        }

        var elapsedMs = 0L
        val targetMs = (profile.totalScrollSeconds.coerceAtLeast(18)) * 1000L
        val idleWindows = planEngagementIdleWindows(targetMs)
        val scrollUpChance = profile.sessionArchetype.scrollUpChance
        val isMobile = profile.fingerprint.isMobile

        // Realistic multi-page browsing mix (~1.7-2.2 avg pages/session across engaged website visitors)
        val plannedHops = when {
            profile.sessionArchetype == SessionArchetype.SKIM_HOPPER -> Random.nextInt(1, 4)
            profile.sessionArchetype == SessionArchetype.DEEP_EXPLORER -> Random.nextInt(1, 4)
            profile.isArticleExplorer -> Random.nextInt(1, profile.sessionArchetype.maxArticleHops + 1)
            profile.sessionArchetype == SessionArchetype.STANDARD_READ && Random.nextInt(100) < 58 -> Random.nextInt(1, 3)
            profile.sessionArchetype == SessionArchetype.BRIEF_READ && Random.nextInt(100) < 25 -> 1
            else -> 0
        }

        val visitedArticleUrls = mutableSetOf(profile.currentUrl)
        var currentPageUrl = profile.currentUrl

        for (hop in 1..plannedHops) {
            if (!scope.isActive || masterJob?.isActive != true || elapsedMs >= targetMs - 14_000L) break

            val preClickMs = Random.nextLong(5500L, 16000L).coerceAtMost((targetMs - elapsedMs) / 2)
            elapsedMs = runHumanScrollWindow(
                slotIdx = slotIdx,
                profileId = profileId,
                totalScrollSeconds = profile.totalScrollSeconds,
                startElapsedMs = elapsedMs,
                endElapsedMs = elapsedMs + preClickMs,
                scrollUpChance = scrollUpChance,
                isMobile = isMobile,
                idleWindows = idleWindows
            )

            if (!scope.isActive || masterJob?.isActive != true || elapsedMs >= targetMs - 10_000L) break

            val articleUrl = findRandomInternalArticleUrl(slotIdx, visitedArticleUrls)
            if (!articleUrl.isNullOrBlank()) {
                visitedArticleUrls.add(articleUrl)
                scrollLinkIntoViewAndAim(slotIdx, articleUrl, isMobile)
                delay(Random.nextLong(650L, 1500L))

                val articleWaitSec = Random.nextInt(8, 22)
                updateProfileById(profileId) {
                    it.copy(
                        articleOpened = true,
                        pagesVisitedCount = it.pagesVisitedCount + 1,
                        currentUrl = articleUrl,
                        phase = BrowserPhase.ARTICLE_WAIT_30S,
                        phaseRemainingSeconds = articleWaitSec
                    )
                }

                val webView = activeWebViews[slotIdx]
                if (webView != null) {
                    if (currentPageUrl.isNotBlank()) {
                        webView.loadUrl(articleUrl, mapOf("Referer" to currentPageUrl))
                    } else {
                        webView.loadUrl(articleUrl)
                    }
                }
                currentPageUrl = articleUrl
                addLog("Browser #$slotIdx navigated to page #${hop + 1} (${articleWaitSec}s read)")

                waitForInitialPageSettle(slotIdx, profileId, maxWaitMs = 5500L)
                for (sec in (articleWaitSec / 2).coerceAtLeast(3) downTo 1) {
                    if (!scope.isActive || masterJob?.isActive != true) return
                    updateProfileById(profileId) {
                        it.copy(phase = BrowserPhase.ARTICLE_WAIT_30S, phaseRemainingSeconds = sec)
                    }
                    if (sec % 3 == 0) captureSlotPreview(slotIdx)
                    delay(1000L)
                }
                // Scroll naturally on the opened internal page as well before next hop or completion
                val hopScrollMs = Random.nextLong(6000L, 14000L).coerceAtMost((targetMs - elapsedMs).coerceAtLeast(4000L))
                elapsedMs = runHumanScrollWindow(
                    slotIdx = slotIdx,
                    profileId = profileId,
                    totalScrollSeconds = profile.totalScrollSeconds,
                    startElapsedMs = elapsedMs,
                    endElapsedMs = (elapsedMs + hopScrollMs).coerceAtMost(targetMs),
                    scrollUpChance = scrollUpChance,
                    isMobile = isMobile,
                    idleWindows = idleWindows
                )
            }
        }

        if (elapsedMs < targetMs) {
            runHumanScrollWindow(
                slotIdx = slotIdx,
                profileId = profileId,
                totalScrollSeconds = profile.totalScrollSeconds,
                startElapsedMs = elapsedMs,
                endElapsedMs = targetMs,
                scrollUpChance = scrollUpChance,
                isMobile = isMobile,
                idleWindows = idleWindows
            )
        }

        // Flush GA4 user_engagement beacon cleanly before destroying WebView
        if (scope.isActive && masterJob?.isActive == true) {
            flushAnalyticsEngagement(slotIdx)
            delay(750L)
            val engagedTotal = engagedCounter.incrementAndGet()
            _sessionState.update { it.copy(engagedSessionsCount = engagedTotal) }
            if (profile.isVideoSession) {
                val completedViews = videoViewsCounter.incrementAndGet()
                _sessionState.update { it.copy(videoViewsCompleted = completedViews) }
                if (hasReachedVideoViewTarget(completedViews, activeTargetVideoViews)) {
                    if (completedViews == activeTargetVideoViews) {
                        addLog("Target video views reached ($completedViews/$activeTargetVideoViews) — stopping automation automatically")
                        stopAutomation()
                    }
                    return
                }
            }
        }
    }

    private suspend fun runHumanScrollWindow(
        slotIdx: Int,
        profileId: String,
        totalScrollSeconds: Int,
        startElapsedMs: Long,
        endElapsedMs: Long,
        scrollUpChance: Int = 24,
        isMobile: Boolean = true,
        idleWindows: List<EngagementIdleWindow> = emptyList()
    ): Long {
        var elapsedMs = startElapsedMs
        var pageActive = true
        while (elapsedMs < endElapsedMs && scope.isActive && masterJob?.isActive == true) {
            val activeIdle = idleWindows.firstOrNull { elapsedMs in it.startOffsetMs until it.endOffsetMs }
            if (activeIdle != null) {
                if (pageActive) {
                    pageActive = false
                    setPageEngagementActive(slotIdx, false)
                }
                val idleUntil = activeIdle.endOffsetMs.coerceAtMost(endElapsedMs)
                while (elapsedMs < idleUntil && scope.isActive && masterJob?.isActive == true) {
                    val tick = (idleUntil - elapsedMs).coerceAtMost(500L)
                    val elapsedSec = (elapsedMs / 1000L).toInt()
                    updateProfileById(profileId) {
                        it.copy(
                            phase = BrowserPhase.PAUSED,
                            scrollElapsedSeconds = elapsedSec,
                            phaseRemainingSeconds = (totalScrollSeconds - elapsedSec).coerceAtLeast(0)
                        )
                    }
                    delay(tick)
                    elapsedMs += tick
                }
                continue
            } else if (!pageActive) {
                pageActive = true
                setPageEngagementActive(slotIdx, true)
            }

            val nextIdleStart = idleWindows
                .firstOrNull { it.startOffsetMs > elapsedMs && it.startOffsetMs < endElapsedMs }
                ?.startOffsetMs ?: endElapsedMs
            val windowLimit = nextIdleStart.coerceAtMost(endElapsedMs)

            val stepsInBurst = Random.nextInt(1, 6)
            for (step in 0 until stepsInBurst) {
                if (elapsedMs >= windowLimit || masterJob?.isActive != true) break

                val roll = Random.nextInt(100)
                val isScrollUp = roll < scrollUpChance
                val speedProfile = Random.nextInt(100)
                val delta = if (isScrollUp) {
                    -Random.nextInt(75, 290)
                } else {
                    when {
                        speedProfile < 25 -> Random.nextInt(55, 145)   // micro reading nudge
                        speedProfile < 80 -> Random.nextInt(165, 365)  // normal paragraph scroll
                        else -> Random.nextInt(370, 610)               // quick skim swipe
                    }
                }

                updateProfileById(profileId) {
                    val elapsedSec = (elapsedMs / 1000L).toInt()
                    it.copy(
                        phase = BrowserPhase.SCROLLING,
                        scrollDirection = if (isScrollUp) "Up" else "Down",
                        scrollElapsedSeconds = elapsedSec,
                        phaseRemainingSeconds = (totalScrollSeconds - elapsedSec).coerceAtLeast(0)
                    )
                }

                performSmoothHumanScroll(slotIdx, delta, isMobile)
                captureSlotPreview(slotIdx)

                val stepDelay = when {
                    speedProfile < 25 -> Random.nextLong(950L, 2100L)
                    speedProfile < 80 -> Random.nextLong(550L, 1450L)
                    else -> Random.nextLong(380L, 880L)
                }.coerceAtMost((windowLimit - elapsedMs).coerceAtLeast(100L))
                delay(stepDelay)
                elapsedMs += stepDelay
            }

            if (elapsedMs >= windowLimit || masterJob?.isActive != true) continue

            // Varied reading pause: brief glance (1.1-2.8s), normal paragraph (3-7s), occasional deep read (8-13s)
            val pauseRoll = Random.nextInt(100)
            val rawPauseMs = when {
                pauseRoll < 30 -> Random.nextLong(1100L, 2800L)
                pauseRoll < 82 -> Random.nextLong(3000L, 7200L)
                else -> Random.nextLong(7800L, 13200L)
            }
            val pauseMs = rawPauseMs.coerceAtMost(windowLimit - elapsedMs)
            val pauseStart = elapsedMs
            while (elapsedMs - pauseStart < pauseMs && masterJob?.isActive == true) {
                val tick = (pauseMs - (elapsedMs - pauseStart)).coerceAtMost(500L)
                val elapsedSec = (elapsedMs / 1000L).toInt()
                updateProfileById(profileId) {
                    it.copy(
                        phase = BrowserPhase.PAUSED,
                        scrollElapsedSeconds = elapsedSec,
                        phaseRemainingSeconds = (totalScrollSeconds - elapsedSec).coerceAtLeast(0)
                    )
                }
                delay(tick)
                elapsedMs += tick
            }
        }
        if (!pageActive) {
            setPageEngagementActive(slotIdx, true)
        }
        return elapsedMs
    }

    private suspend fun findRandomInternalArticleUrl(
        slotIdx: Int,
        excludedUrls: Set<String> = emptySet()
    ): String? {
        val webView = activeWebViews[slotIdx] ?: return null
        val excludedJson = excludedUrls.joinToString(prefix = "[", postfix = "]", separator = ",") {
            "\"${escapeJsonString(it.split('#').first().trimEnd('/'))}\""
        }
        val js = """
            (function() {
              try {
                const curHost = window.location.hostname.replace(/^www\./, '');
                const curHref = window.location.href.split('#')[0].replace(/\/+$/, '');
                const visited = new Set($excludedJson);
                const badExt = /\.(png|jpe?g|gif|webp|svg|pdf|zip|mp4|mp3|css|js|xml|json)$/i;
                const badPath = /\/(login|signin|signup|register|wp-admin|wp-login|cart|checkout|privacy|terms|contact|about|tag|category|author|page)\b/i;

                const candidates = Array.from(document.querySelectorAll('a[href]')).filter(a => {
                  try {
                    const u = new URL(a.href, window.location.href);
                    if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
                    const linkHost = u.hostname.replace(/^www\./, '');
                    if (linkHost !== curHost) return false;
                    const clean = u.href.split('#')[0].replace(/\/+$/, '');
                    if (!clean || clean === curHref || visited.has(clean)) return false;
                    if (badExt.test(u.pathname)) return false;
                    const text = (a.innerText || a.textContent || '').trim();
                    if (text.length < 4 && !a.querySelector('img, h1, h2, h3')) return false;
                    return u.pathname.length > 1;
                  } catch (e) { return false; }
                });

                const preferred = candidates.filter(a => {
                  const u = new URL(a.href, window.location.href);
                  if (badPath.test(u.pathname)) return false;
                  const inContent = !!a.closest('article, main, .post, .entry, .blog, h1, h2, h3, h4');
                  return inContent || u.pathname.length > 12;
                });

                const pool = preferred.length > 0 ? preferred : candidates;
                if (pool.length === 0) return '';
                return pool[Math.floor(Math.random() * pool.length)].href;
              } catch (e) { return ''; }
            })();
        """.trimIndent()

        return suspendCancellableCoroutine { cont ->
            webView.evaluateJavascript(js) { raw ->
                val cleaned = raw?.trim()?.removeSurrounding("\"")
                    ?.replace("\\/", "/")
                    ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                if (cont.isActive) cont.resume(cleaned)
            }
        }
    }

    private fun scrollLinkIntoViewAndAim(slotIdx: Int, targetUrl: String, isMobile: Boolean) {
        val webView = activeWebViews[slotIdx] ?: return
        val escaped = escapeJsonString(targetUrl)
        val js = """
            (function() {
              try {
                const links = Array.from(document.querySelectorAll('a[href]'));
                const el = links.find(a => a.href === "$escaped");
                if (el) {
                  el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                  const rect = el.getBoundingClientRect();
                  const cx = Math.max(10, Math.round(rect.left + rect.width * 0.4));
                  const cy = Math.max(10, Math.round(rect.top + rect.height * 0.5));
                  el.dispatchEvent(new MouseEvent('mouseover', { bubbles: true, clientX: cx, clientY: cy }));
                  if ($isMobile && window.Touch) {
                    const t = new Touch({ identifier: Date.now() % 10000, target: el, clientX: cx, clientY: cy, pageX: cx, pageY: cy + window.scrollY });
                    el.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, touches: [t], targetTouches: [t], changedTouches: [t] }));
                    el.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, touches: [], targetTouches: [], changedTouches: [t] }));
                  }
                }
              } catch (e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun performSmoothHumanScroll(slotIdx: Int, deltaY: Int, isMobile: Boolean = true) {
        val webView = activeWebViews[slotIdx] ?: return
        val x1 = Random.nextInt(45, 290)
        val y1 = Random.nextInt(180, 520)
        val x2 = (x1 + Random.nextInt(-18, 19)).coerceIn(20, 340)
        val y2 = (y1 - (deltaY / 3).coerceIn(-160, 160)).coerceIn(40, 700)
        val js = """
            (function() {
              try {
                const maxY = Math.max(0, (document.documentElement.scrollHeight || document.body.scrollHeight || 0) - window.innerHeight);
                const curY = window.scrollY || window.pageYOffset || 0;
                let targetDelta = $deltaY;
                if (curY + targetDelta > maxY && maxY > 0) {
                  targetDelta = -Math.abs(targetDelta);
                } else if (curY + targetDelta < 0) {
                  targetDelta = Math.abs(targetDelta);
                }
                if ($isMobile && window.Touch) {
                  try {
                    const tgt = document.elementFromPoint($x1, $y1) || document.body;
                    const tid = (Date.now() % 9000) + 1;
                    const tStart = new Touch({ identifier: tid, target: tgt, clientX: $x1, clientY: $y1, pageX: $x1, pageY: $y1 + curY });
                    const tMove = new Touch({ identifier: tid, target: tgt, clientX: $x2, clientY: $y2, pageX: $x2, pageY: $y2 + curY });
                    tgt.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, touches: [tStart], targetTouches: [tStart], changedTouches: [tStart] }));
                    tgt.dispatchEvent(new TouchEvent('touchmove', { bubbles: true, cancelable: true, touches: [tMove], targetTouches: [tMove], changedTouches: [tMove] }));
                    tgt.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, touches: [], targetTouches: [], changedTouches: [tMove] }));
                  } catch (eT) {}
                } else {
                  document.dispatchEvent(new WheelEvent('wheel', { bubbles: true, deltaY: targetDelta, clientX: $x1, clientY: $y1 }));
                }
                window.scrollBy({ top: targetDelta, left: 0, behavior: 'smooth' });
                window.dispatchEvent(new Event('scroll', { bubbles: true }));
                document.dispatchEvent(new MouseEvent('mousemove', {
                  bubbles: true,
                  clientX: $x2,
                  clientY: $y2
                }));
              } catch (e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
        runCatching {
            val nativeDelta = (deltaY / 3)
            if (webView.scrollY + nativeDelta >= 0) {
                webView.scrollBy(0, nativeDelta)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createAndLaunchWebView(
        profile: BrowserProfileState,
        url: String
    ) {
        val fp = profile.fingerprint
        val slotIdx = profile.index
        val isInspected = inspectedSlotIndex == slotIdx
        val webView = try {
            WebView(appContext)
        } catch (t: Throwable) {
            addLog("Browser #$slotIdx WebView init failed: ${t.message ?: t.javaClass.simpleName}", isWarning = true)
            updateProfileById(profile.id) { it.copy(phase = BrowserPhase.ERROR, lastError = t.message) }
            return
        }.apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.VISIBLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }

            settings.apply {
                javaScriptEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                loadsImagesAutomatically = true
                blockNetworkImage = false
                blockNetworkLoads = false
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = false
                setGeolocationEnabled(false)
                offscreenPreRaster = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = fp.userAgent
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                runCatching {
                    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
                }
            }
            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
            }

            val injectionJs = fp.buildInjectionScript(
                isolateStorage = true,
                customCookies = activeCustomCookies,
                trafficReferrer = profile.trafficSource.referrerUrl
            )
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                runCatching {
                    WebViewCompat.addDocumentStartJavaScript(this, injectionJs, setOf("*"))
                }
            }
            addJavascriptInterface(
                SlotAnalyticsBridge(
                    slotIdx = slotIdx,
                    profileId = profile.id,
                    fingerprint = fp,
                    fallbackUrl = url,
                    routeBeaconsThroughClient = (profile.assignedProxy != null)
                ),
                "__ppAnalyticsBridge"
            )

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    updateProfileById(profile.id) { it.copy(loadProgress = newProgress) }
                    if (newProgress >= 40) {
                        captureSlotPreview(slotIdx)
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        updateProfileById(profile.id) { it.copy(pageTitle = title) }
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    return interceptViaSlotProxy(slotIdx, profile, request)
                }

                override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                    view?.evaluateJavascript(injectionJs, null)
                    lastPreviewCaptureMs.remove(slotIdx)
                    if (!pageUrl.isNullOrBlank()) {
                        updateProfileById(profile.id) { it.copy(currentUrl = pageUrl, lastError = null) }
                    }
                }

                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                    view?.evaluateJavascript(injectionJs, null)
                    if (!pageUrl.isNullOrBlank()) {
                        updateProfileById(profile.id) {
                            it.copy(
                                currentUrl = pageUrl,
                                loadProgress = 100,
                                pageTitle = view?.title?.takeIf { t -> t.isNotBlank() } ?: it.pageTitle
                            )
                        }
                    }
                    scope.launch {
                        delay(280L)
                        captureSlotPreview(slotIdx, force = true)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        updateProfileById(profile.id) {
                            it.copy(lastError = error?.description?.toString() ?: "Network error")
                        }
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true) {
                        val code = errorResponse?.statusCode ?: return
                        if (code == 407 || code >= 500) {
                            updateProfileById(profile.id) {
                                it.copy(lastError = "HTTP $code ${errorResponse.reasonPhrase ?: ""}".trim())
                            }
                        }
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    handleRenderProcessGone(slotIdx, profile.id, view)
                    return true
                }
            }
        }

        activeWebViews[slotIdx] = webView
        val targetHost = if (isInspected) inspectorHost else backgroundHost
        targetHost?.let { reparentWebView(webView, it) }
        webView.onResume()
        webView.resumeTimers()
        val ref = profile.trafficSource.referrerUrl
        if (profile.isVideoSession && isDirectVideoFileUrl(url)) {
            val baseOrigin = runCatching {
                val u = java.net.URI(url)
                if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else url
            }.getOrDefault(url)
            webView.loadDataWithBaseURL(baseOrigin, buildDirectVideoPlayerHtml(url), "text/html", "utf-8", url)
        } else if (!ref.isNullOrBlank()) {
            webView.loadUrl(url, mapOf("Referer" to ref))
        } else {
            webView.loadUrl(url)
        }
    }

    private fun handleRenderProcessGone(
        slotIdx: Int,
        profileId: String,
        deadView: WebView?
    ) {
        if (activeWebViews[slotIdx] === deadView) {
            activeWebViews.remove(slotIdx)
        }
        runCatching {
            (deadView?.parent as? ViewGroup)?.removeView(deadView)
            deadView?.destroy()
        }
        val currentProfile = _sessionState.value.profiles.firstOrNull { it.id == profileId }
        if (currentProfile != null && masterJob?.isActive == true && slotProfileIds[slotIdx] == profileId) {
            val recoveries = totalRecoveryCount.incrementAndGet()
            val now = System.currentTimeMillis()
            if (now - lastRendererRecoveryLogMs > 2500L) {
                lastRendererRecoveryLogMs = now
                addLog("WebView renderer recovered cleanly (#$recoveries)", isWarning = true)
            }
            if (recoveries > 40) return
            scope.launch {
                val backoffMs = 600L + (slotIdx * 350L)
                delay(backoffMs)
                if (masterJob?.isActive == true &&
                    slotProfileIds[slotIdx] == profileId &&
                    !activeWebViews.containsKey(slotIdx)
                ) {
                    val reloadUrl = currentProfile.currentUrl
                    if (reloadUrl.isNotBlank()) {
                        createAndLaunchWebView(currentProfile, reloadUrl)
                    }
                }
            }
        }
    }

    private fun reparentWebView(webView: WebView, newParent: FrameLayout) {
        if (webView.parent === newParent) return
        (webView.parent as? ViewGroup)?.removeView(webView)
        newParent.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun configureSlotProxyClient(slotIdx: Int, proxy: ProxyEntity?) {
        slotHttpClients.remove(slotIdx)?.let { old ->
            runCatching { old.dispatcher.executorService.shutdown() }
            runCatching { old.connectionPool.evictAll() }
        }
        if (proxy == null) return
        val slotPort = localProxyServer.registerSlotProxy(slotIdx, proxy)
        val slotCookies = ConcurrentHashMap<String, MutableList<Cookie>>()
        val perSlotCookieJar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                if (cookies.isEmpty()) return
                val hostKey = url.host.lowercase()
                val current = slotCookies.getOrPut(hostKey) { mutableListOf() }
                synchronized(current) {
                    cookies.forEach { incoming ->
                        current.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
                        if (incoming.expiresAt > System.currentTimeMillis()) {
                            current.add(incoming)
                        }
                    }
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val now = System.currentTimeMillis()
                val matches = mutableListOf<Cookie>()
                slotCookies.values.forEach { bucket ->
                    synchronized(bucket) {
                        bucket.removeAll { it.expiresAt <= now }
                        bucket.forEach { c ->
                            if (c.matches(url)) matches.add(c)
                        }
                    }
                }
                return matches
            }
        }
        val dispatcher = Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 16
        }
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", slotPort)))
            .dispatcher(dispatcher)
            .cookieJar(perSlotCookieJar)
            .connectionPool(ConnectionPool(16, 45, TimeUnit.SECONDS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(22, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        slotHttpClients[slotIdx] = client
    }

    private fun interceptViaSlotProxy(
        slotIdx: Int,
        profile: BrowserProfileState,
        request: WebResourceRequest?
    ): WebResourceResponse? {
        val req = request ?: return null
        if (profile.assignedProxy == null) return null
        val uri = req.url ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val method = req.method.uppercase()
        if (method != "GET" && method != "HEAD") return null
        val client = slotHttpClients[slotIdx] ?: return null

        return runCatching {
            val builder = Request.Builder().url(uri.toString())
            if (method == "HEAD") builder.head() else builder.get()

            var hasUa = false
            var hasCookie = false
            var hasReferer = false
            var hasAccept = false
            var hasSecFetchDest = false
            var hasSecFetchMode = false
            var hasSecFetchSite = false
            req.requestHeaders.forEach { (k, v) ->
                val lower = k.lowercase()
                if (lower == "accept-encoding" ||
                    lower == "accept-language" ||
                    lower == "host" ||
                    lower == "content-length" ||
                    lower == "connection" ||
                    lower == "x-requested-with" ||
                    lower.startsWith("sec-ch-ua")
                ) {
                    return@forEach
                }
                if (lower == "user-agent") hasUa = true
                if (lower == "cookie") hasCookie = true
                if (lower == "referer" && v.startsWith("http", ignoreCase = true)) hasReferer = true
                if (lower == "accept") hasAccept = true
                if (lower == "sec-fetch-dest") hasSecFetchDest = true
                if (lower == "sec-fetch-mode") hasSecFetchMode = true
                if (lower == "sec-fetch-site") hasSecFetchSite = true
                if (lower == "referer" && !v.startsWith("http", ignoreCase = true)) {
                    return@forEach
                }
                builder.header(k, v)
            }
            if (!hasCookie) {
                runCatching {
                    val cmCookie = CookieManager.getInstance().getCookie(uri.toString())
                    val nonAnalyticsCmPairs = cmCookie
                        ?.split(';')
                        ?.mapNotNull { part ->
                            val idx = part.indexOf('=')
                            if (idx <= 0) return@mapNotNull null
                            val cName = part.substring(0, idx).trim()
                            val cVal = part.substring(idx + 1).trim()
                            if (cName.isEmpty() || isAnalyticsVisitorCookieName(cName)) null else (cName to cVal)
                        }
                        .orEmpty()
                    if (nonAnalyticsCmPairs.isNotEmpty()) {
                        val parsedHttpUrl = runCatching { client.cookieJar.loadForRequest(uri.toString().toHttpUrl()) }
                            .getOrNull()
                            .orEmpty()
                        val merged = LinkedHashMap<String, String>()
                        nonAnalyticsCmPairs.forEach { (k, v) -> merged[k] = v }
                        parsedHttpUrl.forEach { c -> merged[c.name] = c.value }
                        val headerValue = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
                        if (headerValue.isNotBlank()) {
                            builder.header("Cookie", headerValue)
                        }
                    }
                }
            }
            val fp = profile.fingerprint
            if (!hasUa) builder.header("User-Agent", fp.userAgent)
            if (!hasAccept) {
                builder.header(
                    "Accept",
                    if (req.isForMainFrame) {
                        "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
                    } else {
                        "*/*"
                    }
                )
            }
            val langPrefix = fp.language.substringBefore('-')
            val acceptLang = if (langPrefix.equals("en", ignoreCase = true)) {
                "${fp.language},en;q=0.9"
            } else {
                "${fp.language},$langPrefix;q=0.9,en;q=0.7"
            }
            builder.header("Accept-Language", acceptLang)
            fp.secChUaHeader?.let { builder.header("Sec-CH-UA", it) }
            fp.secChUaMobileHeader?.let { builder.header("Sec-CH-UA-Mobile", it) }
            fp.secChUaPlatformHeader?.let { builder.header("Sec-CH-UA-Platform", it) }

            val livePageUrl = _sessionState.value.profiles.firstOrNull { it.id == profile.id }?.currentUrl
                ?: profile.currentUrl
            val trafficRef = profile.trafficSource.referrerUrl
            if (!hasReferer) {
                if (req.isForMainFrame && !trafficRef.isNullOrBlank()) {
                    builder.header("Referer", trafficRef)
                } else if (!req.isForMainFrame && livePageUrl.startsWith("http", ignoreCase = true)) {
                    builder.header("Referer", livePageUrl)
                }
            }

            val reqPathLower = uri.path?.lowercase().orEmpty()
            if (!hasSecFetchDest) {
                val dest = when {
                    req.isForMainFrame -> "document"
                    reqPathLower.endsWith(".js") || reqPathLower.endsWith(".mjs") -> "script"
                    reqPathLower.endsWith(".css") -> "style"
                    reqPathLower.endsWith(".png") || reqPathLower.endsWith(".jpg") ||
                        reqPathLower.endsWith(".jpeg") || reqPathLower.endsWith(".webp") ||
                        reqPathLower.endsWith(".gif") || reqPathLower.endsWith(".svg") -> "image"
                    reqPathLower.endsWith(".html") || reqPathLower.endsWith(".htm") -> "iframe"
                    else -> "empty"
                }
                builder.header("Sec-Fetch-Dest", dest)
            }
            if (!hasSecFetchMode) {
                builder.header("Sec-Fetch-Mode", if (req.isForMainFrame) "navigate" else "no-cors")
            }
            if (!hasSecFetchSite) {
                val pageHost = runCatching { livePageUrl.toHttpUrl().host }.getOrNull()
                val reqHost = uri.host
                val site = when {
                    req.isForMainFrame && trafficRef.isNullOrBlank() -> "none"
                    pageHost != null && reqHost != null && pageHost.equals(reqHost, ignoreCase = true) -> "same-origin"
                    pageHost != null && reqHost != null &&
                        extractRegistrableDomain(pageHost) == extractRegistrableDomain(reqHost) -> "same-site"
                    else -> "cross-site"
                }
                builder.header("Sec-Fetch-Site", site)
            }

            client.newCall(builder.build()).execute().use { resp ->
                runCatching {
                    val cm = CookieManager.getInstance()
                    var wroteCookies = false
                    generateSequence(resp) { it.priorResponse }.forEach { hop ->
                        val hopUrl = hop.request.url.toString()
                        hop.headers("Set-Cookie").forEach { setCookie ->
                            val cookieName = setCookie.substringBefore('=').trim()
                            if (cookieName.isNotEmpty() && !isAnalyticsVisitorCookieName(cookieName)) {
                                cm.setCookie(hopUrl, setCookie)
                                wroteCookies = true
                            }
                        }
                    }
                    if (wroteCookies) cm.flush()
                }

                // If Cloudflare/WAF challenges OkHttp TLS on a subresource script/iframe, let Chromium load it natively
                if (!req.isForMainFrame && (resp.code == 403 || resp.code == 503)) {
                    return@use null
                }

                val finalUrl = resp.request.url
                val respCtLower = resp.header("Content-Type")?.lowercase().orEmpty()
                val isHtmlNavigation = req.isForMainFrame || respCtLower.contains("text/html")
                if (isHtmlNavigation &&
                    (!finalUrl.host.equals(uri.host, ignoreCase = true) ||
                        !finalUrl.scheme.equals(uri.scheme, ignoreCase = true))
                ) {
                    val escapedDest = finalUrl.toString()
                        .replace("\\", "\\\\")
                        .replace("'", "\\'")
                    val html = "<!doctype html><html><head><script>location.replace('$escapedDest');</script></head><body></body></html>"
                    return@use WebResourceResponse(
                        "text/html",
                        "UTF-8",
                        200,
                        "OK",
                        mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
                    )
                }

                if (resp.code == 304) {
                    return@use null
                }

                val pathLower = uri.path?.lowercase().orEmpty()
                val guessedMime = when {
                    req.isForMainFrame -> "text/html"
                    pathLower.endsWith(".js") || pathLower.endsWith(".mjs") -> "application/javascript"
                    pathLower.endsWith(".css") -> "text/css"
                    pathLower.endsWith(".json") -> "application/json"
                    pathLower.endsWith(".svg") -> "image/svg+xml"
                    pathLower.endsWith(".png") -> "image/png"
                    pathLower.endsWith(".jpg") || pathLower.endsWith(".jpeg") -> "image/jpeg"
                    pathLower.endsWith(".gif") -> "image/gif"
                    pathLower.endsWith(".webp") -> "image/webp"
                    pathLower.endsWith(".html") || pathLower.endsWith(".htm") -> "text/html"
                    else -> "application/octet-stream"
                }
                val contentType = resp.header("Content-Type") ?: guessedMime
                val mimeType = contentType.substringBefore(';').trim().ifBlank { guessedMime }
                val charset = contentType.substringAfter("charset=", "")
                    .substringBefore(';')
                    .trim()
                    .trim('"', '\'')
                    .ifBlank { null }

                val respHeaders = LinkedHashMap<String, String>()
                for (i in 0 until resp.headers.size) {
                    val name = resp.headers.name(i)
                    val lower = name.lowercase()
                    if (lower == "content-encoding" || lower == "content-length" || lower == "transfer-encoding") {
                        continue
                    }
                    respHeaders[name] = resp.headers.value(i)
                }

                val rawBody = if (method == "HEAD" || resp.code == 204) {
                    ByteArray(0)
                } else {
                    val body = resp.body
                    val len = body?.contentLength() ?: -1L
                    if (len > 5L * 1024L * 1024L) {
                        return@use null
                    }
                    body?.bytes() ?: ByteArray(0)
                }

                val statusCode = resp.code.takeIf { it in 100..599 } ?: 200
                val reason = when {
                    statusCode == 204 -> "No Content"
                    resp.message.isNotBlank() -> resp.message
                    else -> "OK"
                }
                WebResourceResponse(
                    mimeType,
                    charset,
                    statusCode,
                    reason,
                    respHeaders,
                    ByteArrayInputStream(rawBody)
                )
            }
        }.getOrNull()
    }

    private inner class SlotAnalyticsBridge(
        private val slotIdx: Int,
        private val profileId: String,
        private val fingerprint: BrowserFingerprint,
        private val fallbackUrl: String,
        private val routeBeaconsThroughClient: Boolean
    ) {
        @JavascriptInterface
        fun shouldInterceptBeacons(): Boolean = routeBeaconsThroughClient

        @JavascriptInterface
        fun isLandingEntryPage(): Boolean {
            val count = _sessionState.value.profiles.firstOrNull { it.id == profileId }?.pagesVisitedCount ?: 1
            return count <= 1
        }

        @JavascriptInterface
        fun loadProfileCookies(host: String?): String {
            val map = profileAnalyticsCookies[profileId] ?: return "[]"
            val cleanHost = host?.trim()?.lowercase().orEmpty()
            val domainKey = extractRegistrableDomain(cleanHost)
            val prefix = "$domainKey|"
            val entries = map.entries
                .filter { (k, _) -> domainKey.isEmpty() || k.startsWith(prefix) || !k.contains('|') }
                .map { (k, v) ->
                    val name = k.substringAfter('|')
                    "[\"${escapeJsonString(name)}\",\"${escapeJsonString(v)}\"]"
                }
            return entries.joinToString(prefix = "[", postfix = "]", separator = ",")
        }

        @JavascriptInterface
        fun saveProfileCookie(host: String?, name: String?, value: String?, deleteFlag: Boolean) {
            val cleanName = name?.trim().orEmpty()
            if (cleanName.isEmpty()) return
            val domainKey = extractRegistrableDomain(host?.trim()?.lowercase().orEmpty())
            val storageKey = "$domainKey|$cleanName"
            val map = profileAnalyticsCookies.getOrPut(profileId) { ConcurrentHashMap() }
            if (deleteFlag) {
                map.remove(storageKey)
            } else {
                map[storageKey] = value.orEmpty()
            }
        }

        @JavascriptInterface
        fun sendRequest(targetUrl: String?, method: String?, body: String?, contentType: String?) {
            val cleanUrl = targetUrl?.trim().orEmpty()
            if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) return
            val client = slotHttpClients[slotIdx] ?: return
            val normalizedMethod = method?.trim()?.uppercase()?.takeIf { it in setOf("GET", "HEAD", "POST", "PUT") } ?: "POST"
            ioBridgeScope.launch {
                runCatching {
                    val builder = Request.Builder()
                        .url(cleanUrl)
                        .header("User-Agent", fingerprint.userAgent)
                        .header("Accept", "*/*")
                        .header("Accept-Language", "${fingerprint.language},${fingerprint.language.substringBefore('-')};q=0.9")
                    fingerprint.secChUaHeader?.let { builder.header("Sec-CH-UA", it) }
                    fingerprint.secChUaMobileHeader?.let { builder.header("Sec-CH-UA-Mobile", it) }
                    fingerprint.secChUaPlatformHeader?.let { builder.header("Sec-CH-UA-Platform", it) }

                    if (normalizedMethod == "GET") {
                        builder.get()
                    } else if (normalizedMethod == "HEAD") {
                        builder.head()
                    } else {
                        val mediaType = (contentType?.takeIf { it.isNotBlank() } ?: "text/plain;charset=UTF-8").toMediaTypeOrNull()
                        val reqBody = (body ?: "").toRequestBody(mediaType)
                        builder.method(normalizedMethod, reqBody)
                    }

                    val currentPage = _sessionState.value.profiles.firstOrNull { it.id == profileId }?.currentUrl ?: fallbackUrl
                    if (currentPage.startsWith("http")) {
                        builder.header("Referer", currentPage)
                        runCatching {
                            val parsedPage = currentPage.toHttpUrl()
                            val originPort = if ((parsedPage.scheme == "http" && parsedPage.port == 80) ||
                                (parsedPage.scheme == "https" && parsedPage.port == 443)
                            ) "" else ":${parsedPage.port}"
                            builder.header("Origin", "${parsedPage.scheme}://${parsedPage.host}$originPort")
                        }
                    }
                    client.newCall(builder.build()).execute().close()
                }
            }
        }

        @JavascriptInterface
        fun sendBeacon(targetUrl: String?, body: String?, contentType: String?) {
            sendRequest(targetUrl, "POST", body, contentType)
        }
    }

    private fun extractRegistrableDomain(host: String): String {
        val clean = host.trim().lowercase().removePrefix("www.")
        if (clean.isEmpty()) return ""
        val parts = clean.split('.')
        return if (parts.size >= 2) "${parts[parts.size - 2]}.${parts[parts.size - 1]}" else clean
    }

    private fun escapeJsonString(raw: String): String {
        return raw.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "")
            .replace("\r", "")
    }

    private fun captureSlotPreview(slotIdx: Int, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val last = lastPreviewCaptureMs[slotIdx] ?: 0L
        if (!force && now - last < 1800L) return
        val webView = activeWebViews[slotIdx] ?: return
        if (!webView.isAttachedToWindow || webView.width <= 0 || webView.height <= 0) return
        lastPreviewCaptureMs[slotIdx] = now
        runCatching {
            val thumbW = 300
            val thumbH = ((thumbW.toFloat() / webView.width.toFloat()) * webView.height.toFloat())
                .toInt()
                .coerceIn(150, 380)
            val bmp = Bitmap.createBitmap(thumbW, thumbH, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.drawColor(android.graphics.Color.WHITE)
            val scaleX = thumbW.toFloat() / webView.width.toFloat()
            val scaleY = thumbH.toFloat() / webView.height.toFloat()
            canvas.scale(scaleX, scaleY)
            canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
            webView.draw(canvas)
            val imageBitmap = bmp.asImageBitmap()
            _slotPreviews.update { current -> current + (slotIdx to imageBitmap) }
        }
    }

    private fun destroySlotWebView(slotIdx: Int) {
        lastPreviewCaptureMs.remove(slotIdx)
        slotProfileIds[slotIdx]?.let { profileAnalyticsCookies.remove(it) }
        _slotPreviews.update { it - slotIdx }
        slotHttpClients.remove(slotIdx)?.let { old ->
            runCatching { old.connectionPool.evictAll() }
        }
        localProxyServer.unregisterSlotProxy(slotIdx)
        val webView = activeWebViews.remove(slotIdx) ?: return
        runCatching {
            webView.onPause()
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    private fun destroyAllWebViews() {
        val keys = activeWebViews.keys.toList()
        slotProfileIds.clear()
        keys.forEach { destroySlotWebView(it) }
    }

    private fun clearAndIsolateNativeStorage() {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            cm.setAcceptCookie(true)
            WebStorage.getInstance().deleteAllData()
        }
    }

    private suspend fun applyWebViewProxyOverride(proxyHostPort: String) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
            withTimeoutOrNull(3000L) {
                suspendCancellableCoroutine { cont ->
                    val proxyConfig = ProxyConfig.Builder()
                        .addProxyRule(proxyHostPort)
                        .build()
                    ProxyController.getInstance().setProxyOverride(proxyConfig, mainExecutor) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
        }
    }

    private suspend fun clearWebViewProxyOverride() {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
            withTimeoutOrNull(3000L) {
                suspendCancellableCoroutine { cont ->
                    ProxyController.getInstance().clearProxyOverride(mainExecutor) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
        }
    }

    private fun updateProfile(
        slotIdx: Int,
        transform: (BrowserProfileState) -> BrowserProfileState
    ) {
        _sessionState.update { state ->
            state.copy(
                profiles = state.profiles.map { profile ->
                    if (profile.index == slotIdx) transform(profile) else profile
                }
            )
        }
    }

    private fun updateProfileById(
        profileId: String,
        transform: (BrowserProfileState) -> BrowserProfileState
    ) {
        _sessionState.update { state ->
            state.copy(
                profiles = state.profiles.map { profile ->
                    if (profile.id == profileId) transform(profile) else profile
                }
            )
        }
    }

    private fun addLog(message: String, isWarning: Boolean = false) {
        _sessionState.update { state ->
            val updated = (listOf(SessionLogEntry(message = message, isWarning = isWarning)) + state.logs)
                .take(40)
            state.copy(logs = updated)
        }
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    companion object {
        /**
         * Decides organically whether the next session should be a quick single-page bounce
         * while smoothly converging around [targetBounceRateTenths] (e.g. 29 = 2.9% bounce / 97.1% engagement)
         * without robotic fixed intervals or consecutive bounce clusters.
         */
        internal fun decideIsBounceSession(
            targetBounceRateTenths: Int,
            totalSoFar: Int,
            bouncesSoFar: Int,
            sessionsSinceLastBounce: Int,
            randomUnit: Double
        ): Boolean {
            val clampedTenths = targetBounceRateTenths.coerceIn(0, 1000)
            if (clampedTenths <= 0) return false
            if (clampedTenths >= 1000) return true

            val targetRatio = clampedTenths / 1000.0
            val expectedBounces = (totalSoFar + 1) * targetRatio
            val deficit = expectedBounces - bouncesSoFar

            // Prevent clustered back-to-back bounces when target bounce rate is low/realistic
            val minGap = when {
                targetRatio <= 0.05 -> 5
                targetRatio <= 0.15 -> 2
                else -> 1
            }
            if (sessionsSinceLastBounce < minGap && deficit < 1.6) {
                return false
            }
            // Don't let the very first session bounce immediately when target bounce rate < 15%
            if (totalSoFar == 0 && targetRatio < 0.15) {
                return false
            }
            // Suppress new bounces when actual bounce count is already well ahead of target budget
            if (deficit < -0.65) {
                return false
            }

            val catchUpProb = when {
                deficit >= 1.8 -> 1.0
                deficit >= 1.2 -> (targetRatio + 0.55).coerceAtMost(0.92)
                deficit >= 0.4 -> (targetRatio + deficit * 0.08).coerceIn(0.0, 0.55)
                else -> (targetRatio + deficit * 0.03).coerceIn(0.0, targetRatio * 1.45)
            }
            return randomUnit < catchUpProb
        }

        internal fun pickSessionArchetype(
            isBounceSession: Boolean,
            isArticleExplorer: Boolean,
            roll: Int
        ): SessionArchetype {
            if (isBounceSession) return SessionArchetype.QUICK_BOUNCE
            val r = roll.coerceIn(0, 99)
            return if (isArticleExplorer) {
                when {
                    r < 48 -> SessionArchetype.DEEP_EXPLORER
                    r < 78 -> SessionArchetype.STANDARD_READ
                    else -> SessionArchetype.SKIM_HOPPER
                }
            } else {
                when {
                    r < 19 -> SessionArchetype.BRIEF_READ
                    r < 64 -> SessionArchetype.STANDARD_READ
                    r < 75 -> SessionArchetype.SKIM_HOPPER
                    else -> SessionArchetype.DEEP_EXPLORER
                }
            }
        }

        internal fun scaledDurationRange(
            archetype: SessionArchetype,
            avgSessionMinutes: Int
        ): IntRange {
            if (archetype.isBounce) return archetype.durationRange
            val scale = avgSessionMinutes.coerceIn(1, 10) / 3.0
            val minSec = (archetype.durationRange.first * scale).toInt().coerceAtLeast(18)
            val maxSec = (archetype.durationRange.last * scale).toInt().coerceAtLeast(minSec + 5)
            return minSec..maxSec
        }

        internal data class EngagementIdleWindow(
            val startOffsetMs: Long,
            val endOffsetMs: Long
        )

        /**
         * Plans natural tab-background / idle windows inside an engaged session so GA4
         * Average engagement time per active user stays realistic (~55%-68% of session duration)
         * while preserving total session duration and keeping the first >=14s active for engagement.
         */
        internal fun planEngagementIdleWindows(
            totalSessionMs: Long,
            random: Random = Random.Default
        ): List<EngagementIdleWindow> {
            if (totalSessionMs < 32_000L) return emptyList()

            val openActiveBufferMs = maxOf(14_000L, (totalSessionMs * 0.17).toLong())
            val closeActiveBufferMs = maxOf(8_000L, (totalSessionMs * 0.10).toLong())
            val usableSpanMs = totalSessionMs - openActiveBufferMs - closeActiveBufferMs
            if (usableSpanMs < 10_000L) return emptyList()

            val targetIdleRatio = 0.32 + random.nextDouble() * 0.13 // 32%..45% idle -> 55%..68% active engagement
            val maxIdleBudgetMs = (usableSpanMs * 0.85).toLong()
            val desiredIdleMs = (totalSessionMs * targetIdleRatio).toLong().coerceIn(4_000L, maxIdleBudgetMs)

            val windowCount = when {
                totalSessionMs < 70_000L -> 1
                totalSessionMs < 200_000L -> 2
                else -> 2 + random.nextInt(2) // 2 or 3 natural pauses/tab switches
            }

            val minActiveGapMs = maxOf(6_000L, (usableSpanMs * 0.08).toLong())
            val effectiveCount = windowCount.coerceAtMost(
                (((usableSpanMs - desiredIdleMs) / minActiveGapMs).toInt() + 1).coerceAtLeast(1)
            )
            if (effectiveCount == 1) {
                val maxStart = openActiveBufferMs + (usableSpanMs - desiredIdleMs).coerceAtLeast(0L)
                val start = if (maxStart > openActiveBufferMs) {
                    random.nextLong(openActiveBufferMs, maxStart + 1)
                } else {
                    openActiveBufferMs
                }
                return listOf(EngagementIdleWindow(start, start + desiredIdleMs))
            }

            val rawWeights = List(effectiveCount) { 0.75 + random.nextDouble() * 0.5 }
            val weightSum = rawWeights.sum()
            val durations = rawWeights.mapIndexed { idx, w ->
                if (idx == effectiveCount - 1) {
                    0L
                } else {
                    ((desiredIdleMs * (w / weightSum)).toLong()).coerceAtLeast(2_000L)
                }
            }.toMutableList()
            val usedExceptLast = durations.take(effectiveCount - 1).sum()
            durations[effectiveCount - 1] = (desiredIdleMs - usedExceptLast).coerceAtLeast(2_000L)

            val totalAllocatedIdle = durations.sum()
            val remainingActiveSpace = (usableSpanMs - totalAllocatedIdle).coerceAtLeast(0L)
            val gapCount = effectiveCount - 1
            val gapBase = (remainingActiveSpace / (gapCount + 2)).coerceAtLeast(0L)

            val result = mutableListOf<EngagementIdleWindow>()
            var cursor = openActiveBufferMs + (gapBase / 2)
            for (i in 0 until effectiveCount) {
                val dur = durations[i]
                val maxAllowedEnd = totalSessionMs - closeActiveBufferMs
                val start = cursor.coerceAtMost((maxAllowedEnd - dur).coerceAtLeast(openActiveBufferMs))
                val end = (start + dur).coerceAtMost(maxAllowedEnd)
                if (end > start) {
                    result.add(EngagementIdleWindow(start, end))
                }
                cursor = end + gapBase + if (i < gapCount && gapBase > 4_000L) {
                    random.nextLong(-gapBase / 4, gapBase / 4 + 1)
                } else {
                    0L
                }
            }
            return result
        }

        internal fun isVideoSessionUrl(url: String, videoUrls: Set<String>): Boolean {
            if (videoUrls.isEmpty()) return false
            val normalized = url.trim().trimEnd('/').lowercase()
            return normalized in videoUrls
        }

        internal fun hasReachedVideoViewTarget(completedViews: Int, targetViews: Int): Boolean {
            return targetViews > 0 && completedViews >= targetViews
        }

        internal fun shouldFinishVideoWatch(
            elapsedMs: Long,
            fallbackTargetMs: Long,
            videoFound: Boolean,
            videoEnded: Boolean,
            videoDurationSec: Double,
            videoCurrentTimeSec: Double,
            maxVideoWatchMs: Long = 30 * 60 * 1000L
        ): Boolean {
            if (elapsedMs >= maxVideoWatchMs) return true
            if (videoFound && videoEnded) return true
            if (videoFound && videoDurationSec.isFinite() && videoDurationSec > 5.0) {
                if (videoCurrentTimeSec >= videoDurationSec - 1.0) return true
                val maxExpectedMs = ((videoDurationSec + 20.0) * 1000.0).toLong().coerceAtMost(maxVideoWatchMs)
                return elapsedMs >= maxExpectedMs
            }
            return elapsedMs >= fallbackTargetMs
        }

        internal fun shouldTriggerInitialPlayClick(
            pageReady: Boolean,
            videoPlaying: Boolean,
            videoEnded: Boolean,
            playButtonVisible: Boolean
        ): Boolean {
            return pageReady && !videoPlaying && !videoEnded && playButtonVisible
        }

        internal fun shouldRetryVideoPlayAfterCheck(
            alreadyRetried: Boolean,
            videoPlaying: Boolean,
            videoEnded: Boolean,
            timeAdvancing: Boolean,
            videoElementFound: Boolean,
            pageReady: Boolean
        ): Boolean {
            if (alreadyRetried) return false
            if (videoPlaying || videoEnded || timeAdvancing) return false
            if (!pageReady) return false
            return videoElementFound
        }

        internal fun shouldFinishVideoTimer(
            elapsedMs: Long,
            timerMinutes: Int
        ): Boolean {
            val targetMs = timerMinutes.coerceIn(1, 30) * 60_000L
            return elapsedMs >= targetMs
        }

        internal fun isDirectVideoFileUrl(url: String): Boolean {
            val clean = url.trim().substringBefore('#').substringBefore('?').lowercase()
            return clean.endsWith(".mp4") ||
                clean.endsWith(".m3u8") ||
                clean.endsWith(".webm") ||
                clean.endsWith(".mov") ||
                clean.endsWith(".m4v") ||
                clean.endsWith(".ogg") ||
                clean.endsWith(".ogv")
        }

        internal fun buildDirectVideoPlayerHtml(videoUrl: String): String {
            val safeSrc = videoUrl
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
            return """
                <!DOCTYPE html>
                <html>
                <head>
                  <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
                  <style>
                    html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;display:flex;align-items:center;justify-content:center;}
                    video{width:100%;height:100%;max-height:100vh;object-fit:contain;background:#000;}
                  </style>
                </head>
                <body>
                  <video id="ppDirectPlayer" src="$safeSrc" autoplay muted playsinline controls loop preload="auto"></video>
                  <script>
                    (function(){
                      var v = document.getElementById('ppDirectPlayer');
                      if (!v) return;
                      v.muted = true;
                      v.playsInline = true;
                      var tryPlay = function(){
                        try {
                          if (!v.paused || v.ended) return;
                          var p = v.play();
                          if (p && p.catch) p.catch(function(){});
                        } catch(e){}
                      };
                      v.addEventListener('canplay', tryPlay, { once: true });
                      tryPlay();
                      setTimeout(tryPlay, 400);
                    })();
                  </script>
                </body>
                </html>
            """.trimIndent()
        }

        internal fun selectNextUnusedSingleProxyCandidate(
            pool: List<ProxyEntity>,
            consumedIds: Set<Long>,
            attemptedIds: Set<Long>,
            consumedKeys: Set<String> = emptySet()
        ): ProxyEntity? {
            return pool
                .filter {
                    !it.isUsed &&
                        it.id !in consumedIds &&
                        it.id !in attemptedIds &&
                        it.credentialKey !in consumedKeys
                }
                .shuffled()
                .firstOrNull()
        }

        internal fun shouldCloseSlotWhenSingleExhausted(
            proxyPoolMode: ProxyPoolMode,
            hadLiveProxies: Boolean,
            nextProxy: ProxyEntity?
        ): Boolean {
            return proxyPoolMode == ProxyPoolMode.SINGLE && hadLiveProxies && nextProxy == null
        }

        internal fun isAnalyticsVisitorCookieName(name: String): Boolean {
            return ANALYTICS_VISITOR_COOKIE_REGEX.matches(name.trim())
        }

        private val ANALYTICS_VISITOR_COOKIE_REGEX = Regex(
            "^(_ga(_.*)?|_gid|_gat.*|_gali|_gcl_.*|_fbp|_fbc|_clck|_clsk|_ym_.*|_uetsid|_uetvid|__utm.*|_pin_unauth|_ttp|_tt_enable_cookie)$"
        )
    }
}
