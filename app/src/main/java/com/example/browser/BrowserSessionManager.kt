package com.example.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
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
import com.example.data.TrafficSource
import com.example.network.LocalProxyServer
import com.example.network.ProxyChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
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

    private val activeWebViews = ConcurrentHashMap<Int, WebView>() // keyed by slot index (1..N)
    private val slotProfileIds = ConcurrentHashMap<Int, String>()
    private val activeSlotIps = ConcurrentHashMap<Int, String>()
    private val activeSlotProxyIds = ConcurrentHashMap<Int, Long>()
    private val slotIpVerifiedUnique = ConcurrentHashMap<Int, Boolean>()
    private val ipAllocationMutex = Mutex()
    private var latestLiveProxies: List<ProxyEntity> = emptyList()
    private var activeCustomCookies: List<CustomCookie> = emptyList()
    private var activeTrafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH
    private var directSessionIp: String? = null

    private var backgroundHost: FrameLayout? = null
    private var inspectorHost: FrameLayout? = null
    private var inspectedSlotIndex: Int? = null

    private val _sessionState = MutableStateFlow(RunnerSessionState())
    val sessionState: StateFlow<RunnerSessionState> = _sessionState.asStateFlow()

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
        webView.visibility = View.VISIBLE
        webView.onResume()
        reparentWebView(webView, container)
    }

    fun detachInspectorHost(slotIndex: Int) {
        if (inspectedSlotIndex == slotIndex) {
            inspectedSlotIndex = null
        }
        inspectorHost = null
        val webView = activeWebViews[slotIndex] ?: return
        val bg = backgroundHost ?: return
        webView.visibility = View.VISIBLE
        reparentWebView(webView, bg)
    }

    fun startAutomation(
        targetUrls: List<String>,
        profileCount: Int,
        liveProxies: List<ProxyEntity>,
        customCookies: List<CustomCookie> = emptyList(),
        trafficSource: TrafficSource = TrafficSource.GOOGLE_SEARCH
    ) {
        stopAutomation(clearProxyAsync = false)

        val cleanedUrls = targetUrls.map { normalizeUrl(it) }.filter { it.contains('.') }
        if (cleanedUrls.isEmpty()) return
        latestLiveProxies = liveProxies
        activeCustomCookies = customCookies
        activeTrafficSource = trafficSource
        directSessionIp = null

        masterJob = scope.launch {
            totalRecoveryCount.set(0)
            rotationCounter.set(0)
            activeSlotIps.clear()
            activeSlotProxyIds.clear()

            val explorerTargetCount = ((profileCount * 2) / 5).coerceAtLeast(1)
            val explorerSlots = (1..profileCount).shuffled().take(explorerTargetCount).toSet()

            addLog(
                "Launching $profileCount independent browsers ($explorerTargetCount Article Explorers) " +
                    "across ${cleanedUrls.size} link(s) • Source: ${trafficSource.label}" +
                    if (customCookies.isNotEmpty()) " • ${customCookies.size} cookies active" else ""
            )

            if (liveProxies.isEmpty()) {
                directSessionIp = ProxyChecker.checkDirectExitIp()
            }

            val shuffledStartProxies = liveProxies.shuffled()
            val initialProfiles = (1..profileCount).map { slotIdx ->
                buildFreshProfile(
                    slotIdx = slotIdx,
                    generation = 1,
                    isArticleExplorer = slotIdx in explorerSlots,
                    cleanedUrls = cleanedUrls,
                    assignedProxy = shuffledStartProxies.getOrNull((slotIdx - 1) % shuffledStartProxies.size.coerceAtLeast(1)),
                    exitIp = if (liveProxies.isEmpty()) directSessionIp else null,
                    cookieCount = customCookies.size,
                    trafficSource = trafficSource
                )
            }

            // Configure and await local proxy tunnel BEFORE launching any WebView
            val usingTunnel = liveProxies.isNotEmpty()
            val tunnelPort: Int? = if (usingTunnel) {
                val port = withContext(Dispatchers.IO) {
                    val portNum = localProxyServer.start()
                    val uaMap = initialProfiles.mapNotNull { p ->
                        p.assignedProxy?.let { p.fingerprint.userAgent to it }
                    }.toMap()
                    localProxyServer.updateRoutingTable(liveProxies.shuffled(), uaMap)
                    portNum
                }
                applyWebViewProxyOverride("127.0.0.1:$port")
                addLog("Proxy tunnel active on 127.0.0.1:$port (${liveProxies.size} random live proxies)")
                port
            } else {
                clearWebViewProxyOverride()
                addLog(
                    "Running in Direct mode (IP: ${directSessionIp ?: "Local Network"})",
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
                    profileCount = profileCount,
                    activeCookiesCount = customCookies.size,
                    trafficSource = trafficSource,
                    usingProxyTunnel = usingTunnel,
                    localTunnelPort = tunnelPort,
                    profiles = initialProfiles
                )
            }

            // Launch each slot as its own independent self-rotating worker
            initialProfiles.forEachIndexed { idx, firstProfile ->
                launch {
                    if (idx > 0) delay(idx * 340L)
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
        activeSlotIps.clear()
        activeSlotProxyIds.clear()
        slotIpVerifiedUnique.clear()
        localProxyServer.stop()
        if (clearProxyAsync) {
            scope.launch {
                clearWebViewProxyOverride()
            }
        }
        inspectedSlotIndex = null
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
            updateProfile(slotIdx) {
                it.copy(
                    assignedProxy = newProxy ?: it.assignedProxy,
                    currentExitIp = newIp ?: it.currentExitIp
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
        trafficSource: TrafficSource = activeTrafficSource
    ): BrowserProfileState {
        val fp = FingerprintGenerator.generate(cycleNumber = generation, profileIndex = slotIdx)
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
            phase = if (assignedProxy != null) BrowserPhase.CHANGING_IP else BrowserPhase.LOADING,
            phaseRemainingSeconds = 10,
            totalScrollSeconds = scrollTotal,
            scrollElapsedSeconds = 0,
            currentUrl = chosenUrl
        )
    }

    private suspend fun resolveUniqueProxyAndIp(
        slotIdx: Int,
        liveProxies: List<ProxyEntity>,
        previousIp: String?,
        previousProxyId: Long? = null
    ): Pair<ProxyEntity?, String?> {
        if (liveProxies.isEmpty()) return null to null

        val (initialUsedIps, initialUsedProxyIds) = ipAllocationMutex.withLock {
            activeSlotIps.filterKeys { it != slotIdx }.values.toSet() to
                activeSlotProxyIds.filterKeys { it != slotIdx }.values.toSet()
        }

        // Build truly randomized candidate order:
        // 1) Completely unused proxy ID & exit IP (and not the slot's previous proxy/IP)
        // 2) Different proxy ID from previous & unseen exit IP
        // 3) Any other proxy ID != previousProxyId
        // 4) Previous proxy fallback (when list size == 1 or everything else failed)
        val tier1 = liveProxies.filter { p ->
            val ip = p.exitIp
            p.id != previousProxyId &&
                !initialUsedProxyIds.contains(p.id) &&
                (ip.isNullOrBlank() || (!initialUsedIps.contains(ip) && ip != previousIp))
        }.shuffled()
        val tier2 = liveProxies.filter { p ->
            p !in tier1 &&
                p.id != previousProxyId &&
                (p.exitIp.isNullOrBlank() || (!initialUsedIps.contains(p.exitIp) && p.exitIp != previousIp))
        }.shuffled()
        val tier3 = liveProxies.filter { p ->
            p !in tier1 && p !in tier2 && p.id != previousProxyId
        }.shuffled()
        val tier4 = liveProxies.filter { it.id == previousProxyId }
        val candidateOrder = (tier1 + tier2 + tier3 + tier4).distinctBy { it.id }

        val maxAttempts = (liveProxies.size * 2).coerceIn(3, 12)
        var fallbackPair: Pair<ProxyEntity, String>? = null

        for (attempt in 0 until maxAttempts) {
            if (masterJob?.isActive != true) break
            val candidate = if (attempt < candidateOrder.size) {
                candidateOrder[attempt]
            } else {
                candidateOrder.random()
            }
            val result = ProxyChecker.checkProxy(candidate)
            val freshIp = result.exitIp

            if (result.isLive && !freshIp.isNullOrBlank()) {
                if (fallbackPair == null ||
                    (fallbackPair.first.id == previousProxyId && candidate.id != previousProxyId)
                ) {
                    fallbackPair = candidate to freshIp
                }

                val claimed = ipAllocationMutex.withLock {
                    val usedIpsNow = activeSlotIps.filterKeys { it != slotIdx }.values.toSet()
                    val usedProxiesNow = activeSlotProxyIds.filterKeys { it != slotIdx }.values.toSet()
                    val ipCollides = usedIpsNow.contains(freshIp)
                    val sameAsPrevIp = previousIp != null && freshIp == previousIp
                    val sameAsPrevProxy = liveProxies.size > 1 && previousProxyId != null && candidate.id == previousProxyId
                    val proxyAlreadyHeldByOther = liveProxies.size > usedProxiesNow.size && usedProxiesNow.contains(candidate.id)
                    if (!ipCollides && !sameAsPrevIp && !sameAsPrevProxy && !proxyAlreadyHeldByOther) {
                        activeSlotIps[slotIdx] = freshIp
                        activeSlotProxyIds[slotIdx] = candidate.id
                        slotIpVerifiedUnique[slotIdx] = true
                        true
                    } else {
                        false
                    }
                }
                if (claimed) {
                    return candidate to freshIp
                }

                addLog(
                    "Browser #$slotIdx got duplicate IP ($freshIp) — picking random proxy...",
                    isWarning = true
                )
            }
        }

        // If every available proxy resolves to the same IP (e.g., 1 static IP), allow fallback without looping
        if (fallbackPair != null) {
            val collides = ipAllocationMutex.withLock {
                val usedNow = activeSlotIps.filterKeys { it != slotIdx }.values.toSet()
                val isDup = usedNow.contains(fallbackPair.second)
                activeSlotIps[slotIdx] = fallbackPair.second
                activeSlotProxyIds[slotIdx] = fallbackPair.first.id
                slotIpVerifiedUnique[slotIdx] = !isDup
                isDup
            }
            addLog(
                "Browser #$slotIdx using IP ${fallbackPair.second} (add more rotating/unique proxies for distinct IPs)",
                isWarning = collides
            )
            return fallbackPair.first to fallbackPair.second
        }

        slotIpVerifiedUnique[slotIdx] = false
        val randomProxy = (liveProxies.filter { it.id != previousProxyId }.randomOrNull() ?: liveProxies.random())
        return randomProxy to randomProxy.exitIp
    }

    private fun refreshTunnelRoutingTable(liveProxies: List<ProxyEntity>) {
        if (liveProxies.isEmpty()) return
        val activeProfiles = _sessionState.value.profiles
        val uaMap = activeProfiles.mapNotNull { p ->
            p.assignedProxy?.let { p.fingerprint.userAgent to it }
        }.toMap()
        localProxyServer.updateRoutingTable(liveProxies.shuffled(), uaMap)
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
        var previousIp: String? = null
        var previousProxyId: Long? = null

        while (scope.isActive && masterJob?.isActive == true) {
            // 1. Verify and enforce a unique random proxy & exit IP before loading the target website
            if (liveProxies.isNotEmpty()) {
                updateProfile(slotIdx) { it.copy(phase = BrowserPhase.CHANGING_IP) }
                val (uniqueProxy, uniqueIp) = resolveUniqueProxyAndIp(
                    slotIdx = slotIdx,
                    liveProxies = liveProxies,
                    previousIp = previousIp,
                    previousProxyId = previousProxyId
                )
                currentProfile = currentProfile.copy(
                    assignedProxy = uniqueProxy ?: currentProfile.assignedProxy,
                    currentExitIp = uniqueIp
                )
                previousIp = uniqueIp
                previousProxyId = uniqueProxy?.id ?: currentProfile.assignedProxy?.id
                _sessionState.update { state ->
                    state.copy(
                        profiles = state.profiles.map { p ->
                            if (p.index == slotIdx) currentProfile else p
                        }
                    )
                }
                refreshTunnelRoutingTable(liveProxies)
            }

            if (!scope.isActive || masterJob?.isActive != true) break

            slotProfileIds[slotIdx] = currentProfile.id
            createAndLaunchWebView(currentProfile, currentProfile.currentUrl)

            // 2. Execute single browser lifecycle (10s wait -> optional random article + 30s wait -> 2-3m human scroll)
            runSingleProfileLifecycle(currentProfile)

            if (!scope.isActive || masterJob?.isActive != true) break

            // 3. Immediately close ONLY this browser & launch a fresh randomized browser with a new random proxy/IP
            generation++
            val totalDone = rotationCounter.incrementAndGet()
            updateProfile(slotIdx) { it.copy(phase = BrowserPhase.COMPLETED, phaseRemainingSeconds = 0) }
            destroySlotWebView(slotIdx)
            activeSlotIps.remove(slotIdx)
            activeSlotProxyIds.remove(slotIdx)

            delay(450L)
            if (!scope.isActive || masterJob?.isActive != true) break

            val nextRandomProxy = liveProxies.filter { it.id != previousProxyId }.randomOrNull()
                ?: liveProxies.randomOrNull()
            val nextProfile = buildFreshProfile(
                slotIdx = slotIdx,
                generation = generation,
                isArticleExplorer = isArticleExplorer,
                cleanedUrls = cleanedUrls,
                assignedProxy = nextRandomProxy,
                exitIp = if (liveProxies.isEmpty()) directSessionIp else null,
                cookieCount = activeCustomCookies.size,
                trafficSource = activeTrafficSource
            )

            _sessionState.update { state ->
                state.copy(
                    totalRotations = totalDone,
                    profiles = state.profiles.map { p ->
                        if (p.index == slotIdx) nextProfile else p
                    }
                )
            }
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
            delay(1000L)
        }

        // Duplicate IP safety re-check after page launch: if another concurrent slot ended up with the same IP
        // while unique IPs are expected, automatically switch proxy and refresh the browser!
        val myIp = _sessionState.value.profiles.firstOrNull { it.id == profileId }?.currentExitIp
        if (!myIp.isNullOrBlank() && slotIpVerifiedUnique[slotIdx] == true) {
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
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false)
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = true
                setGeolocationEnabled(false)
                offscreenPreRaster = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = fp.userAgent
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

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    updateProfileById(profile.id) { it.copy(loadProgress = newProgress) }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        updateProfileById(profile.id) { it.copy(pageTitle = title) }
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                    view?.evaluateJavascript(injectionJs, null)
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
        (webView.parent as? ViewGroup)?.removeView(webView)
        newParent.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun destroySlotWebView(slotIdx: Int) {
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
            cm.setAcceptCookie(false)
            WebStorage.getInstance().deleteAllData()
        }
    }

    private suspend fun applyWebViewProxyOverride(proxyHostPort: String) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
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

    private suspend fun clearWebViewProxyOverride() {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
            suspendCancellableCoroutine { cont ->
                ProxyController.getInstance().clearProxyOverride(mainExecutor) {
                    if (cont.isActive) cont.resume(Unit)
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
}
