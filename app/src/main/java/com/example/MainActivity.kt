package com.example

import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.ProxyStatus
import com.example.ui.MainViewModel
import com.example.ui.screens.BrowsersScreen
import com.example.ui.screens.LiveBrowserInspectorOverlay
import com.example.ui.screens.ProxiesScreen
import com.example.ui.screens.RunnerDashboardScreen
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.ProxyPulseTheme

private enum class AppTab {
    RUNNER,
    PROXIES,
    BROWSERS
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }
        setContent {
            ProxyPulseTheme {
                ProxyPulseApp()
            }
        }
    }
}

@Composable
fun ProxyPulseApp(
    viewModel: MainViewModel = viewModel()
) {
    val proxies by viewModel.proxies.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
    val slotPreviews by viewModel.slotPreviews.collectAsStateWithLifecycle()
    val requestsRouted by viewModel.requestsRouted.collectAsStateWithLifecycle()
    val isCheckingAll by viewModel.isCheckingAll.collectAsStateWithLifecycle()
    val inspectedSlotIndex by viewModel.inspectedSlotIndex.collectAsStateWithLifecycle()
    val uiMessage by viewModel.uiMessage.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.RUNNER) }
    val snackbarHostState = remember { SnackbarHostState() }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.browserManager.stopAutomation()
        }
    }

    LaunchedEffect(uiMessage) {
        uiMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    if (currentTab != AppTab.RUNNER && inspectedSlotIndex == null) {
        BackHandler {
            currentTab = AppTab.RUNNER
        }
    }

    val liveProxyCount = remember(proxies) {
        proxies.count { !it.isUsed && it.statusEnum == ProxyStatus.LIVE }
    }
    val inspectedProfile = remember(inspectedSlotIndex, sessionState.profiles) {
        sessionState.profiles.firstOrNull { it.index == inspectedSlotIndex }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Behind-UI attached WebView host (View.VISIBLE behind opaque Scaffold) so analytics & scroll timers fire on all profiles
        AndroidView(
            factory = { ctx ->
                FrameLayout(ctx).also { host ->
                    viewModel.registerBackgroundHost(host)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(-1f)
        )

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = currentTab == AppTab.RUNNER,
                        onClick = { currentTab = AppTab.RUNNER },
                        icon = {
                            Icon(
                                imageVector = if (currentTab == AppTab.RUNNER) {
                                    Icons.Rounded.PlayCircle
                                } else {
                                    Icons.Outlined.PlayCircle
                                },
                                contentDescription = stringResource(R.string.tab_runner)
                            )
                        },
                        label = { Text(stringResource(R.string.tab_runner)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ElectricCyan,
                            selectedTextColor = ElectricCyan,
                            indicatorColor = ElectricCyanContainer
                        ),
                        modifier = Modifier.testTag("nav_runner")
                    )

                    NavigationBarItem(
                        selected = currentTab == AppTab.PROXIES,
                        onClick = { currentTab = AppTab.PROXIES },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (liveProxyCount > 0) {
                                        Badge(containerColor = EmeraldLive) {
                                            Text(liveProxyCount.toString())
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (currentTab == AppTab.PROXIES) {
                                        Icons.Rounded.Dns
                                    } else {
                                        Icons.Outlined.Dns
                                    },
                                    contentDescription = stringResource(R.string.tab_proxies)
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.tab_proxies)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ElectricCyan,
                            selectedTextColor = ElectricCyan,
                            indicatorColor = ElectricCyanContainer
                        ),
                        modifier = Modifier.testTag("nav_proxies")
                    )

                    NavigationBarItem(
                        selected = currentTab == AppTab.BROWSERS,
                        onClick = { currentTab = AppTab.BROWSERS },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (sessionState.isRunning && sessionState.profiles.isNotEmpty()) {
                                        Badge(containerColor = ElectricCyan) {
                                            Text(sessionState.profiles.size.toString())
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (currentTab == AppTab.BROWSERS) {
                                        Icons.Rounded.Tab
                                    } else {
                                        Icons.Outlined.Tab
                                    },
                                    contentDescription = stringResource(R.string.tab_browsers)
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.tab_browsers)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ElectricCyan,
                            selectedTextColor = ElectricCyan,
                            indicatorColor = ElectricCyanContainer
                        ),
                        modifier = Modifier.testTag("nav_browsers")
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (currentTab) {
                    AppTab.RUNNER -> RunnerDashboardScreen(
                        settings = settings,
                        proxies = proxies,
                        sessionState = sessionState,
                        requestsRouted = requestsRouted,
                        onUrlChange = viewModel::updateTargetUrl,
                        onVideoUrlChange = viewModel::updateVideoUrl,
                        onTargetVideoViewsChange = viewModel::updateTargetVideoViews,
                        onVideoWatchDurationChange = viewModel::selectVideoWatchDurationMinutes,
                        onTrafficSourceSelect = viewModel::selectTrafficSource,
                        onProxyPoolModeSelect = viewModel::selectProxyPoolMode,
                        onProfileCountSelect = viewModel::selectProfileCount,
                        onDirectFallbackChange = viewModel::setAllowDirectFallback,
                        onTargetBounceRateChange = viewModel::selectTargetBounceRateTenths,
                        onAvgSessionDurationChange = viewModel::selectAvgSessionDurationMinutes,
                        onAutoUtmChange = viewModel::setAutoUtmEnabled,
                        onCookiesToggle = viewModel::setCookiesEnabled,
                        onSaveCookies = { raw -> viewModel.saveAndApplyCookies(raw, enableImmediately = true) },
                        onToggleStartStop = viewModel::toggleStartStop,
                        onNavigateToProxies = { currentTab = AppTab.PROXIES },
                        onNavigateToBrowsers = { currentTab = AppTab.BROWSERS }
                    )

                    AppTab.PROXIES -> ProxiesScreen(
                        proxies = proxies,
                        activePoolMode = settings.proxyPoolMode,
                        isCheckingAll = isCheckingAll,
                        onSelectPoolMode = viewModel::selectProxyPoolMode,
                        onAddSingleProxy = viewModel::addSingleProxy,
                        onAddBulkProxies = viewModel::addBulkProxies,
                        onCheckProxy = viewModel::checkProxy,
                        onCheckAll = viewModel::checkAllProxies,
                        onDeleteProxy = viewModel::deleteProxy,
                        onClearDead = viewModel::clearDeadProxies,
                        onClearUsed = viewModel::clearUsedProxies
                    )

                    AppTab.BROWSERS -> BrowsersScreen(
                        sessionState = sessionState,
                        slotPreviews = slotPreviews,
                        rawSavedCookies = settings.rawCookies,
                        onInspectProfile = viewModel::openInspector,
                        onRefreshIp = viewModel::refreshBrowserIp,
                        onSaveGlobalCookies = { raw -> viewModel.saveAndApplyCookies(raw, enableImmediately = true) },
                        onGoToRunner = { currentTab = AppTab.RUNNER }
                    )
                }
            }
        }

        // Full-screen interactive WebView Inspector when user opens any running browser
        if (inspectedProfile != null) {
            LiveBrowserInspectorOverlay(
                profile = inspectedProfile,
                onAttachHost = viewModel::attachInspectorHost,
                onDetachHost = viewModel::closeInspector,
                onRefreshIp = viewModel::refreshBrowserIp,
                onReloadPage = viewModel::reloadBrowser,
                onInjectSlotCookies = viewModel::injectCookiesToSlot,
                onReadSlotCookies = viewModel::readSlotCookies,
                onClose = viewModel::closeInspector
            )
        }
    }
}
