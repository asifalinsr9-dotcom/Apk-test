package com.example.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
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
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.data.CustomCookie
import com.example.data.ProxyEntity
import com.example.data.ProxyPoolMode
import com.example.data.TrafficSource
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

data class BrowserProfileState(
    val id: String,
    val index: Int,
    val generation: Int = 1,
    val isArticleExplorer: Boolean = false,
    val articleOpened: Boolean = false,
    val fingerprint: BrowserFingerprint,
    val assignedProxy: ProxyEntity?,
    val currentExitIp: String? = null,
    val customCookieCount: Int = 0,
    val trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH,
    val phase: BrowserPhase = BrowserPhase.LOADING,
    val phaseRemainingSeconds: Int = 10,
    val totalScrollSeconds: Int = 150,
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
    val profiles: List<BrowserProfileState> = emptyList(),
    val logs: List<SessionLogEntry> = emptyList()
)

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
        profileCount: Int,
        liveProxies: List<ProxyEntity>,
        customCookies: List<CustomCookie> = emptyList(),
        trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH,
        proxyPoolMode: ProxyPoolMode = ProxyPoolMode.ROTATING,
        allowDirectFallback: Boolean = true,
        onSingleProxyUsed: (proxyId: Long, exitIp: String?) -> Unit = { _, _ -> }
    ) {
        stopAutomation(clearProxyAsync = false)

        val cleanedUrls = targetUrls.map { normalizeUrl(it) }.filter { it.contains('.') }
        if (cleanedUrls.isEmpty()) return
        latestLiveProxies = liveProxies
        activeCustomCookies = customCookies
        activeTrafficSource = trafficSource
        activeProxyPoolMode = proxyPoolMode
        activeAllowDirectFallback = allowDirectFallback
        onSingleProxyUsedCallback = onSingleProxyUsed
        directSessionIp = null

        masterJob = scope.launch {
            totalRecoveryCount.set(0)
            rotationCounter.set(0)
            activeSlotIps.clear()
            activeSlotProxyIds.clear()
            sessionUsedIps.clear()
            verifiedProxyIps.clear()
            consumedSingleProxyIds.clear()
            consumedSingleProxyKeys.clear()
            localProxyServer.strictSingleMode = (proxyPoolMode == ProxyPoolMode.SINGLE)

            val explorerTargetCount = ((profileCount * 2) / 5).coerceAtLeast(1)
            val explorerSlots = (1..profileCount).shuffled().take(explorerTargetCount).toSet()

            addLog(
                "Launching $profileCount browsers ($explorerTargetCount Article Explorers) • " +
                    "Mode: ${proxyPoolMode.label} • Source: ${trafficSource.label}" +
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
                        buildFreshProfile(
                            slotIdx = slotIdx,
                            generation = 1,
                            isArticleExplorer = slotIdx in explorerSlots,
                            cleanedUrls = cleanedUrls,
                            assignedProxy = assignedProxy,
                            exitIp = resolvedExitIp,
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

            val summaryUrl = if (cleanedUrls.size == 1) {
                cleanedUrls.first()
            } else {
                "${cleanedUrls.size} random links"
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
            withContext(Dispatchers.IO) {
                configureSlotProxyClient(slotIdx, resolvedProxy)
            }
            updateProfile(slotIdx) {
                it.copy(
                    assignedProxy = resolvedProxy,
                    currentExitIp = newIp ?: it.currentExitIp,
                    phase = BrowserPhase.LOADING
                )
            }
            refreshTunnelRoutingTable(liveProxies)
            val webView = activeWebViews[slotIdx]
            if (webView != null) {
                addLog("Browser #$slotIdx refreshed with IP ${newIp ?: "Direct"}")
                val ref = activeTrafficSource.referrerUrl
                if (!ref.isNullOrBlank()) {
                    webView.loadUrl(current.currentUrl, mapOf("Referer" to ref))
                } else {
                    webView.loadUrl(current.currentUrl)
                }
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
        cookieCount: Int = activeCustomCookies.size,
        trafficSource: TrafficSource = activeTrafficSource,
        excludeUserAgent: String? = null
    ): BrowserProfileState {
        val fp = FingerprintGenerator.generate(
            cycleNumber = generation,
            profileIndex = slotIdx,
            excludeUserAgent = excludeUserAgent
        )
        val chosenUrl = cleanedUrls.random()
        val scrollTotal = Random.nextInt(120, 181) // 2 to 3 minutes
        return BrowserProfileState(
            id = fp.profileId,
            index = slotIdx,
            generation = generation,
            isArticleExplorer = isArticleExplorer,
            articleOpened = false,
            fingerprint = fp,
            assignedProxy = assignedProxy,
            currentExitIp = exitIp,
            customCookieCount = cookieCount,
            trafficSource = trafficSource,
            phase = BrowserPhase.LOADING,
            phaseRemainingSeconds = 10,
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
            addLog(
                "Browser #$slotIdx opened ${currentProfile.currentUrl} (${currentProfile.trafficSource.label}) • IP ${currentProfile.currentExitIp ?: "Direct"}"
            )

            // Execute single browser lifecycle (10s wait -> optional random article + 30s wait -> 2-3m human scroll)
            runSingleProfileLifecycle(currentProfile)

            if (!scope.isActive || masterJob?.isActive != true) break

            // Immediately close ONLY this browser & auto-start a fresh randomized profile without waiting on other browsers
            generation++
            val totalDone = rotationCounter.incrementAndGet()
            updateProfile(slotIdx) { it.copy(phase = BrowserPhase.COMPLETED, phaseRemainingSeconds = 0) }
            destroySlotWebView(slotIdx)
            activeSlotIps.remove(slotIdx)
            activeSlotProxyIds.remove(slotIdx)

            delay(450L)
            if (!scope.isActive || masterJob?.isActive != true) break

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

            val nextProfile = buildFreshProfile(
                slotIdx = slotIdx,
                generation = generation,
                isArticleExplorer = isArticleExplorer,
                cleanedUrls = cleanedUrls,
                assignedProxy = nextProxy,
                exitIp = resolvedNextIp,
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

    private suspend fun runSingleProfileLifecycle(profile: BrowserProfileState) {
        val slotIdx = profile.index
        val profileId = profile.id

        // Phase 1: Initial 10 second wait
        for (sec in 10 downTo 1) {
            if (!scope.isActive || masterJob?.isActive != true) return
            updateProfileById(profileId) {
                it.copy(phase = BrowserPhase.WAITING_10S, phaseRemainingSeconds = sec)
            }
            if (sec % 2 == 0) {
                captureSlotPreview(slotIdx)
            }
            delay(1000L)
        }

        // Duplicate IP safety re-check after page launch (Rotating pool only): if another concurrent slot
        // ended up with the same IP while unique IPs are expected, automatically switch proxy and refresh!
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

        var elapsedMs = 0L
        val targetMs = profile.totalScrollSeconds * 1000L

        // Special 2-of-5 behavior: brief landing scroll, then open a random article inside the website,
        // wait 30 seconds on that article, then scroll!
        if (profile.isArticleExplorer) {
            val preClickMs = Random.nextLong(5000L, 9000L).coerceAtMost(targetMs)
            elapsedMs = runHumanScrollWindow(slotIdx, profileId, profile.totalScrollSeconds, elapsedMs, elapsedMs + preClickMs)

            if (scope.isActive && masterJob?.isActive == true && elapsedMs < targetMs) {
                val articleUrl = findRandomInternalArticleUrl(slotIdx)
                if (!articleUrl.isNullOrBlank()) {
                    val internalReferer = profile.currentUrl
                    if (internalReferer.isNotBlank()) {
                        activeWebViews[slotIdx]?.loadUrl(articleUrl, mapOf("Referer" to internalReferer))
                    } else {
                        activeWebViews[slotIdx]?.loadUrl(articleUrl)
                    }
                    updateProfileById(profileId) {
                        it.copy(
                            articleOpened = true,
                            currentUrl = articleUrl,
                            phase = BrowserPhase.ARTICLE_WAIT_30S,
                            phaseRemainingSeconds = 30
                        )
                    }
                    addLog("Browser #$slotIdx opened random article -> waiting 30s")

                    for (sec in 30 downTo 1) {
                        if (!scope.isActive || masterJob?.isActive != true) return
                        updateProfileById(profileId) {
                            it.copy(phase = BrowserPhase.ARTICLE_WAIT_30S, phaseRemainingSeconds = sec)
                        }
                        delay(1000L)
                    }
                }
            }
        }

        runHumanScrollWindow(slotIdx, profileId, profile.totalScrollSeconds, elapsedMs, targetMs)
    }

    private suspend fun runHumanScrollWindow(
        slotIdx: Int,
        profileId: String,
        totalScrollSeconds: Int,
        startElapsedMs: Long,
        endElapsedMs: Long
    ): Long {
        var elapsedMs = startElapsedMs
        while (elapsedMs < endElapsedMs && scope.isActive && masterJob?.isActive == true) {
            val stepsInBurst = Random.nextInt(2, 6)
            for (step in 0 until stepsInBurst) {
                if (elapsedMs >= endElapsedMs || masterJob?.isActive != true) break

                val roll = Random.nextInt(100)
                val isScrollUp = roll < 24
                val delta = if (isScrollUp) {
                    -Random.nextInt(90, 290)
                } else {
                    Random.nextInt(150, 440)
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

                performSmoothHumanScroll(slotIdx, delta)
                captureSlotPreview(slotIdx)

                val stepDelay = Random.nextLong(650L, 1450L)
                delay(stepDelay)
                elapsedMs += stepDelay
            }

            if (elapsedMs >= endElapsedMs || masterJob?.isActive != true) break

            val pauseMs = Random.nextLong(1800L, 5200L).coerceAtMost(endElapsedMs - elapsedMs)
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
        return elapsedMs
    }

    private suspend fun findRandomInternalArticleUrl(slotIdx: Int): String? {
        val webView = activeWebViews[slotIdx] ?: return null
        val js = """
            (function() {
              try {
                const curHost = window.location.hostname.replace(/^www\./, '');
                const curHref = window.location.href.split('#')[0].replace(/\/+$/, '');
                const badExt = /\.(png|jpe?g|gif|webp|svg|pdf|zip|mp4|mp3|css|js|xml|json)$/i;
                const badPath = /\/(login|signin|signup|register|wp-admin|wp-login|cart|checkout|privacy|terms|contact|about|tag|category|author|page)\b/i;

                const candidates = Array.from(document.querySelectorAll('a[href]')).filter(a => {
                  try {
                    const u = new URL(a.href, window.location.href);
                    if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
                    const linkHost = u.hostname.replace(/^www\./, '');
                    if (linkHost !== curHost) return false;
                    const clean = u.href.split('#')[0].replace(/\/+$/, '');
                    if (!clean || clean === curHref) return false;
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

    private fun performSmoothHumanScroll(slotIdx: Int, deltaY: Int) {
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
                window.scrollBy({ top: targetDelta, left: 0, behavior: 'smooth' });
                window.dispatchEvent(new Event('scroll', { bubbles: true }));
                document.dispatchEvent(new MouseEvent('mousemove', {
                  bubbles: true,
                  clientX: ${Random.nextInt(40, 300)},
                  clientY: ${Random.nextInt(80, 500)}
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
                cacheMode = WebSettings.LOAD_NO_CACHE
                userAgentString = fp.userAgent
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
                    userAgent = fp.userAgent,
                    language = fp.language,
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
        if (!ref.isNullOrBlank()) {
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
            var hasLang = false
            var hasCookie = false
            req.requestHeaders.forEach { (k, v) ->
                val lower = k.lowercase()
                if (lower == "accept-encoding" || lower == "host" || lower == "content-length" || lower == "connection") {
                    return@forEach
                }
                if (lower == "user-agent") hasUa = true
                if (lower == "accept-language") hasLang = true
                if (lower == "cookie") hasCookie = true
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
            if (!hasLang) builder.header("Accept-Language", "${fp.language},${fp.language.substringBefore('-')};q=0.9")
            val trafficRef = profile.trafficSource.referrerUrl
            if (req.isForMainFrame && !trafficRef.isNullOrBlank() && req.requestHeaders.keys.none { it.equals("Referer", true) }) {
                builder.header("Referer", trafficRef)
            }

            client.newCall(builder.build()).execute().use { resp ->
                runCatching {
                    val cm = CookieManager.getInstance()
                    val finalUrlStr = resp.request.url.toString()
                    resp.headers("Set-Cookie").forEach { setCookie ->
                        val cookieName = setCookie.substringBefore('=').trim()
                        if (cookieName.isNotEmpty() && !isAnalyticsVisitorCookieName(cookieName)) {
                            cm.setCookie(finalUrlStr, setCookie)
                        }
                    }
                }

                val finalUrl = resp.request.url
                if (req.isForMainFrame &&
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
        private val userAgent: String,
        private val language: String,
        private val fallbackUrl: String,
        private val routeBeaconsThroughClient: Boolean
    ) {
        @JavascriptInterface
        fun shouldInterceptBeacons(): Boolean = routeBeaconsThroughClient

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
                        .header("User-Agent", userAgent)
                        .header("Accept", "*/*")
                        .header("Accept-Language", "$language,${language.substringBefore('-')};q=0.9")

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
