package com.example.ui.screens

import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.browser.BrowserPhase
import com.example.browser.BrowserProfileState
import com.example.browser.RunnerSessionState
import com.example.ui.components.CookiesEditorDialog
import com.example.ui.components.StatusPill
import com.example.ui.components.formatDuration
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.CoralContainer
import com.example.ui.theme.CoralDead
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletNode

@Composable
fun BrowsersScreen(
    sessionState: RunnerSessionState,
    slotPreviews: Map<Int, ImageBitmap> = emptyMap(),
    rawSavedCookies: String,
    onInspectProfile: (Int) -> Unit,
    onRefreshIp: (Int) -> Unit,
    onSaveGlobalCookies: (String) -> Unit,
    onGoToRunner: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showGlobalCookiesDialog by remember { mutableStateOf(false) }
    val uniqueRunningIps = remember(sessionState.profiles) {
        sessionState.profiles.mapNotNull { it.currentExitIp?.takeIf { ip -> ip.isNotBlank() } }.toSet()
    }
    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "In-App Browsers",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (sessionState.isRunning) {
                            "${uniqueRunningIps.size} Unique IPs • ${sessionState.trafficSource.label} • ${sessionState.totalRotations} Rotated"
                        } else {
                            "Start a session to spawn randomized browser profiles"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showGlobalCookiesDialog = true },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("browsers_cookies_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cookie,
                            contentDescription = "Manage cookies",
                            tint = AmberPulse,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (sessionState.activeCookiesCount > 0) {
                                "${sessionState.activeCookiesCount}"
                            } else {
                                "Cookies"
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    if (sessionState.isRunning) {
                        StatusPill(
                            label = "${sessionState.profiles.size} ACTIVE",
                            color = EmeraldLive,
                            containerColor = EmeraldContainer
                        )
                    }
                }
            }
        }

        if (!sessionState.isRunning || sessionState.profiles.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    color = VioletContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.size(68.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tab,
                        contentDescription = "No active browsers",
                        tint = VioletNode,
                        modifier = Modifier.padding(18.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "No Active Browser Profiles",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Select 5, 10, or 20 browsers and enter a link on the Runner tab. Every browser runs inside the app and can be opened live for inspection.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(18.dp))
                Button(
                    onClick = onGoToRunner,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricCyan,
                        contentColor = Color(0xFF0A0E17)
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Go to Runner", fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(sessionState.profiles, key = { it.index }) { profile ->
                    BrowserProfileCard(
                        profile = profile,
                        previewBitmap = slotPreviews[profile.index],
                        onOpenLive = { onInspectProfile(profile.index) },
                        onRefreshIp = { onRefreshIp(profile.index) }
                    )
                }
            }
        }
    }

    if (showGlobalCookiesDialog) {
        CookiesEditorDialog(
            title = "Browser Cookies",
            subtitle = "Add cookies to apply across all active & rotated browsers.",
            initialText = rawSavedCookies,
            confirmLabel = "Apply to Browsers",
            onDismiss = { showGlobalCookiesDialog = false },
            onConfirm = { raw ->
                onSaveGlobalCookies(raw)
                showGlobalCookiesDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserProfileCard(
    profile: BrowserProfileState,
    previewBitmap: ImageBitmap?,
    onOpenLive: () -> Unit,
    onRefreshIp: () -> Unit
) {
    val fp = profile.fingerprint
    val (phaseText, phaseColor, phaseBg) = when (profile.phase) {
        BrowserPhase.CHANGING_IP -> Triple("Changing IP...", AmberPulse, AmberContainer)
        BrowserPhase.LOADING -> Triple("Loading ${profile.loadProgress}%", ElectricCyan, ElectricCyanContainer)
        BrowserPhase.WAITING_10S -> Triple("Wait ${profile.phaseRemainingSeconds}s", AmberPulse, AmberContainer)
        BrowserPhase.ARTICLE_WAIT_30S -> Triple(
            "Article Wait ${profile.phaseRemainingSeconds}s",
            VioletNode,
            VioletContainer
        )
        BrowserPhase.SCROLLING -> Triple(
            "Scroll ${profile.scrollDirection} • ${formatDuration(profile.phaseRemainingSeconds)} left",
            EmeraldLive,
            EmeraldContainer
        )
        BrowserPhase.PAUSED -> Triple(
            "Paused • ${formatDuration(profile.phaseRemainingSeconds)} left",
            ElectricCyan,
            ElectricCyanContainer
        )
        BrowserPhase.COMPLETED -> Triple("Rotating...", VioletNode, VioletContainer)
        BrowserPhase.ERROR -> Triple("Error", CoralDead, CoralContainer)
    }

    val scrollProgress = if (profile.totalScrollSeconds > 0) {
        (profile.scrollElapsedSeconds.toFloat() / profile.totalScrollSeconds.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable { onOpenLive() }
            .testTag("browser_card_${profile.index}"),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = ElectricCyanContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "#${profile.index}",
                                style = MaterialTheme.typography.labelLarge,
                                color = ElectricCyan,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (profile.isVideoSession) {
                                "Video Player #${profile.index} • ${profile.pageTitle.ifBlank { "Auto-Play" }}"
                            } else {
                                profile.pageTitle.ifBlank { "Browser #${profile.index} • Gen ${profile.generation}" }
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append("Gen #${profile.generation} • ")
                                if (profile.isArticleExplorer) {
                                    append(if (profile.articleOpened) "Article Open • " else "Article Mode • ")
                                }
                                append(profile.assignedProxy?.let {
                                    val userHint = if (it.username.isNotBlank()) " (${it.username.take(14)})" else ""
                                    "${it.protocolEnum.label} ${it.endpointDisplay}$userHint"
                                } ?: "Direct")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (profile.isArticleExplorer) VioletNode else if (profile.assignedProxy != null) EmeraldLive else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (profile.currentUrl.isNotBlank()) {
                            Text(
                                text = profile.currentUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                StatusPill(
                    label = phaseText,
                    color = phaseColor,
                    containerColor = phaseBg
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Prominent Running IP Bar
            Surface(
                color = if (!profile.currentExitIp.isNullOrBlank()) {
                    EmeraldContainer.copy(alpha = 0.65f)
                } else {
                    AmberContainer.copy(alpha = 0.65f)
                },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (!profile.currentExitIp.isNullOrBlank()) {
                        EmeraldLive.copy(alpha = 0.45f)
                    } else {
                        AmberPulse.copy(alpha = 0.45f)
                    }
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = "Running IP",
                            tint = if (!profile.currentExitIp.isNullOrBlank()) EmeraldLive else AmberPulse,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        val geoSuffix = profile.ipGeoInfo?.summaryBadge?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                        Text(
                            text = "Running IP: ${profile.currentExitIp ?: if (profile.assignedProxy != null) "Checking IP..." else "Direct"}$geoSuffix",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (profile.ipGeoInfo?.isHosting == true) {
                                AmberPulse
                            } else if (!profile.currentExitIp.isNullOrBlank()) {
                                EmeraldLive
                            } else {
                                AmberPulse
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (profile.customCookieCount > 0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "${profile.customCookieCount} Cookies",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LinearProgressIndicator(
                progress = {
                    if (profile.phase == BrowserPhase.WAITING_10S) {
                        val totalInit = profile.initialWaitSeconds.coerceAtLeast(1).toFloat()
                        ((totalInit - profile.phaseRemainingSeconds) / totalInit).coerceIn(0f, 1f)
                    } else {
                        scrollProgress
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50)),
                color = phaseColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FingerprintChip("Source: ${profile.trafficSource.label}", highlightColor = ElectricCyan)
                FingerprintChip(
                    text = "${profile.sessionArchetype.label} (${profile.pagesVisitedCount}p)",
                    highlightColor = if (profile.sessionArchetype.isBounce) AmberPulse else EmeraldLive
                )
                FingerprintChip("TZ: ${fp.timezone.substringAfter('/')} • ${fp.language}")
                FingerprintChip("Screen: ${fp.screenWidth}x${fp.screenHeight}")
                FingerprintChip("Canvas: ${fp.canvasHash}")
                FingerprintChip("GPU: ${fp.webglRenderer.take(22)}")
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = fp.userAgent.take(40) + "...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = onRefreshIp,
                    modifier = Modifier.testTag("refresh_ip_button_${profile.index}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Change IP and refresh browser",
                        tint = AmberPulse,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Open Live",
                        style = MaterialTheme.typography.labelMedium,
                        color = ElectricCyan,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = "Open Browser Live",
                        tint = ElectricCyan,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Mini Live Preview Frame showing clearly whether the browser page has loaded
            val hasError = !profile.lastError.isNullOrBlank() || profile.phase == BrowserPhase.ERROR
            val isLoaded = !hasError && profile.loadProgress >= 100
            val frameBorderColor = when {
                hasError -> CoralDead.copy(alpha = 0.7f)
                isLoaded -> EmeraldLive.copy(alpha = 0.65f)
                else -> AmberPulse.copy(alpha = 0.55f)
            }
            val frameBadgeColor = when {
                hasError -> CoralDead
                isLoaded -> EmeraldLive
                else -> AmberPulse
            }
            val frameStatusText = when {
                hasError -> "Not Loaded: ${profile.lastError ?: "Load Error"}"
                isLoaded -> "Loaded (${profile.loadProgress}%) • ${profile.pageTitle.ifBlank { "Page Ready" }}"
                else -> "Loading ${profile.loadProgress}%..."
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(114.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenLive() }
                    .testTag("browser_preview_frame_${profile.index}"),
                color = Color(0xFF0A0E17),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, frameBorderColor)
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = "Browser #${profile.index} live page preview",
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = when {
                                    hasError -> "Page failed to load"
                                    profile.loadProgress > 0 -> "Loading page (${profile.loadProgress}%)..."
                                    else -> "Connecting to page..."
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = frameBadgeColor,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = profile.currentUrl.ifBlank { "Initializing WebView" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color(0x000A0E17), Color(0xE60A0E17))
                                )
                            )
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = frameStatusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = frameBadgeColor,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Preview",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FingerprintChip(
    text: String,
    highlightColor: Color? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, highlightColor?.copy(alpha = 0.45f) ?: MaterialTheme.colorScheme.outlineVariant)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = highlightColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (highlightColor != null) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun LiveBrowserInspectorOverlay(
    profile: BrowserProfileState,
    onAttachHost: (Int, FrameLayout) -> Unit,
    onDetachHost: () -> Unit,
    onRefreshIp: (Int) -> Unit,
    onReloadPage: (Int) -> Unit,
    onInjectSlotCookies: (Int, String) -> Unit,
    onReadSlotCookies: suspend (Int) -> String,
    onClose: () -> Unit
) {
    BackHandler {
        onClose()
    }

    var showFingerprintDetails by remember { mutableStateOf(false) }
    var showSlotCookieDialog by remember { mutableStateOf(false) }
    var liveDocCookies by remember { mutableStateOf("") }

    LaunchedEffect(showSlotCookieDialog, profile.index) {
        if (showSlotCookieDialog) {
            liveDocCookies = onReadSlotCookies(profile.index)
        }
    }

    DisposableEffect(profile.index) {
        onDispose {
            onDetachHost()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Inspector Top Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close Inspector",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (profile.isVideoSession) {
                                "Video Player #${profile.index} (Gen #${profile.generation}) • ${profile.pageTitle.ifBlank { "Live Video" }}"
                            } else {
                                "Browser #${profile.index} (Gen #${profile.generation}) • ${profile.pageTitle.ifBlank { "Live View" }}"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Running IP: ${profile.currentExitIp ?: "Checking"} • ${profile.currentUrl}",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldLive,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { showSlotCookieDialog = true },
                        modifier = Modifier.testTag("inspector_cookies_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cookie,
                            contentDescription = "View or add cookies for this browser",
                            tint = ElectricCyan
                        )
                    }
                    IconButton(
                        onClick = { onRefreshIp(profile.index) },
                        modifier = Modifier.testTag("inspector_refresh_ip_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Switch IP and reload page",
                            tint = AmberPulse
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    val pillColor = when (profile.phase) {
                        BrowserPhase.CHANGING_IP -> AmberPulse
                        BrowserPhase.WAITING_10S -> AmberPulse
                        BrowserPhase.ARTICLE_WAIT_30S -> VioletNode
                        BrowserPhase.SCROLLING -> EmeraldLive
                        BrowserPhase.PAUSED -> ElectricCyan
                        else -> VioletNode
                    }
                    val pillBg = when (profile.phase) {
                        BrowserPhase.CHANGING_IP -> AmberContainer
                        BrowserPhase.WAITING_10S -> AmberContainer
                        BrowserPhase.ARTICLE_WAIT_30S -> VioletContainer
                        BrowserPhase.SCROLLING -> EmeraldContainer
                        BrowserPhase.PAUSED -> ElectricCyanContainer
                        else -> VioletContainer
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (profile.phase == BrowserPhase.SCROLLING) {
                            Icon(
                                imageVector = if (profile.scrollDirection == "Up") {
                                    Icons.Rounded.ArrowUpward
                                } else {
                                    Icons.Rounded.ArrowDownward
                                },
                                contentDescription = null,
                                tint = EmeraldLive,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                        } else if (profile.phase == BrowserPhase.PAUSED) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = null,
                                tint = ElectricCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        StatusPill(
                            label = when (profile.phase) {
                                BrowserPhase.CHANGING_IP -> "NEW IP"
                                BrowserPhase.WAITING_10S -> "WAIT ${profile.phaseRemainingSeconds}s"
                                BrowserPhase.ARTICLE_WAIT_30S -> "ARTICLE ${profile.phaseRemainingSeconds}s"
                                else -> formatDuration(profile.phaseRemainingSeconds)
                            },
                            color = pillColor,
                            containerColor = pillBg
                        )
                    }
                }
                if (profile.loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { profile.loadProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = ElectricCyan
                    )
                }
                if (!profile.lastError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AmberContainer.copy(alpha = 0.7f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Page notice: ${profile.lastError}",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberPulse,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(
                            onClick = { onReloadPage(profile.index) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("Reload", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                        }
                    }
                }
            }
        }

        // Live WebView Surface
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).also { container ->
                        onAttachHost(profile.index, container)
                    }
                },
                update = { container ->
                    if (container.childCount == 0) {
                        onAttachHost(profile.index, container)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Bottom Fingerprint Telemetry Drawer
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showFingerprintDetails = !showFingerprintDetails }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = "Fingerprint details",
                            tint = ElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Spoofed Fingerprint & Proxy",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Icon(
                        imageVector = if (showFingerprintDetails) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = "Toggle fingerprint details",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (showFingerprintDetails) {
                    val fp = profile.fingerprint
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Running IP: ${profile.currentExitIp ?: "Direct / Verifying"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Proxy: ${profile.assignedProxy?.let { "${it.protocolEnum.label}://${it.endpointDisplay}" } ?: "Direct"} • Cookies: ${profile.customCookieCount} • Source: ${profile.trafficSource.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = EmeraldLive
                        )
                        Text(
                            text = "Device ID: ${fp.deviceId}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Screen: ${fp.screenSummary} (${fp.platform})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Canvas: ${fp.canvasHash} (Seed ${fp.canvasNoiseSeed})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "WebGL: ${fp.webglVendor} / ${fp.webglRenderer}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "UA: ${fp.userAgent}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showSlotCookieDialog) {
        CookiesEditorDialog(
            title = "Browser #${profile.index} Cookies",
            subtitle = "Inject cookies directly into this live browser session.",
            initialText = "",
            liveDocumentCookies = liveDocCookies.ifBlank { "No cookies set yet on this page" },
            confirmLabel = "Inject Cookies",
            onDismiss = { showSlotCookieDialog = false },
            onConfirm = { raw ->
                onInjectSlotCookies(profile.index, raw)
                showSlotCookieDialog = false
            }
        )
    }
}
