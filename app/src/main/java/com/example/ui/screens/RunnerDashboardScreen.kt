package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.browser.BrowserPhase
import com.example.browser.RunnerSessionState
import com.example.data.CookieParser
import com.example.data.ProxyCategory
import com.example.data.ProxyEntity
import com.example.data.ProxyPoolMode
import com.example.data.ProxyStatus
import com.example.data.RunnerSettings
import com.example.data.TrafficSource
import com.example.data.UrlParser
import com.example.ui.components.CookiesEditorDialog
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMetricCard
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunnerDashboardScreen(
    settings: RunnerSettings,
    proxies: List<ProxyEntity>,
    sessionState: RunnerSessionState,
    requestsRouted: Long,
    onUrlChange: (String) -> Unit,
    onVideoUrlChange: (String) -> Unit,
    onTargetVideoViewsChange: (Int) -> Unit,
    onVideoWatchDurationChange: (Int) -> Unit,
    onTrafficSourceSelect: (TrafficSource) -> Unit,
    onProxyPoolModeSelect: (ProxyPoolMode) -> Unit,
    onProfileCountSelect: (Int) -> Unit,
    onDirectFallbackChange: (Boolean) -> Unit,
    onTargetBounceRateChange: (Int) -> Unit,
    onAvgSessionDurationChange: (Int) -> Unit,
    onAutoUtmChange: (Boolean) -> Unit,
    onCookiesToggle: (Boolean) -> Unit,
    onSaveCookies: (String) -> Unit,
    onToggleStartStop: () -> Unit,
    onNavigateToProxies: () -> Unit,
    onNavigateToBrowsers: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val clipboardManager = LocalClipboardManager.current
    var urlDraft by remember(settings.targetUrl) { mutableStateOf(settings.targetUrl) }
    val parsedLinks = remember(urlDraft) { UrlParser.parseLinks(urlDraft) }
    var videoUrlDraft by remember(settings.videoUrl) { mutableStateOf(settings.videoUrl) }
    val parsedVideoLinks = remember(videoUrlDraft) { UrlParser.parseLinks(videoUrlDraft) }
    var videoViewsDraft by remember {
        mutableStateOf(if (settings.targetVideoViews > 0) settings.targetVideoViews.toString() else "")
    }
    androidx.compose.runtime.LaunchedEffect(settings.targetVideoViews) {
        val currentParsed = videoViewsDraft.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 0
        if (currentParsed != settings.targetVideoViews) {
            videoViewsDraft = if (settings.targetVideoViews > 0) settings.targetVideoViews.toString() else ""
        }
    }
    val parsedCookies = remember(settings.rawCookies) { CookieParser.parse(settings.rawCookies) }
    var showCookiesDialog by remember { mutableStateOf(false) }
    var trafficSourceExpanded by remember { mutableStateOf(false) }

    val rotatingPool = remember(proxies) {
        proxies.filter { it.categoryEnum == ProxyCategory.ROTATING && !it.isUsed }
    }
    val singlePool = remember(proxies) {
        proxies.filter { it.categoryEnum == ProxyCategory.SINGLE && !it.isUsed }
    }
    val usedCount = remember(proxies) { proxies.count { it.isUsed } }
    val rotatingLive = remember(rotatingPool) { rotatingPool.filter { it.statusEnum == ProxyStatus.LIVE } }
    val singleLive = remember(singlePool) { singlePool.filter { it.statusEnum == ProxyStatus.LIVE } }
    val liveProxies = if (settings.proxyPoolMode == ProxyPoolMode.ROTATING) rotatingLive else singleLive
    val activePoolTotalCount = if (settings.proxyPoolMode == ProxyPoolMode.ROTATING) rotatingPool.size else singlePool.size

    val scrollingCount = remember(sessionState.profiles) {
        sessionState.profiles.count { it.phase == BrowserPhase.SCROLLING || it.phase == BrowserPhase.PAUSED }
    }
    val waitingCount = remember(sessionState.profiles) {
        sessionState.profiles.count {
            it.phase == BrowserPhase.WAITING_10S || it.phase == BrowserPhase.ARTICLE_WAIT_30S
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Banner Card
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(158.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_proxy_header_1796760864050),
                        contentDescription = "Network telemetry illustration",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color(0x990A0E17),
                                        Color(0xEE0A0E17)
                                    )
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "ProxyPulse",
                                    style = MaterialTheme.typography.headlineLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Multi-Browser Fingerprint & Proxy Runner",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (sessionState.isRunning) {
                                StatusPill(
                                    label = "RUNNING • ${sessionState.totalRotations} ROTATED",
                                    color = EmeraldLive,
                                    containerColor = EmeraldContainer
                                )
                            } else {
                                StatusPill(
                                    label = "READY",
                                    color = ElectricCyan,
                                    containerColor = ElectricCyanContainer
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (sessionState.isRunning) {
                                    "${sessionState.profiles.size} Active • $waitingCount Waiting • $scrollingCount Scrolling"
                                } else {
                                    "${liveProxies.size} ${settings.proxyPoolMode.label} Live • ${settings.profileCount} Browser Slots"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = ElectricCyan
                            )
                            if (sessionState.isRunning) {
                                OutlinedButton(
                                    onClick = onNavigateToBrowsers,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.6f))
                                ) {
                                    Text(
                                        text = "Inspect Browsers",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ElectricCyan
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Telemetry Summary Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TelemetryMetricCard(
                    title = if (settings.proxyPoolMode == ProxyPoolMode.ROTATING) "Rotating Live" else "Single Unused",
                    value = "${liveProxies.size}/$activePoolTotalCount",
                    subtitle = if (settings.proxyPoolMode == ProxyPoolMode.SINGLE) {
                        "$usedCount Used & Locked"
                    } else if (liveProxies.isEmpty()) {
                        "Tap to add"
                    } else {
                        "Reusable Gateway"
                    },
                    accentColor = if (liveProxies.isNotEmpty()) EmeraldLive else AmberPulse,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onNavigateToProxies() }
                )
                TelemetryMetricCard(
                    title = "Tunnel Traffic",
                    value = if (sessionState.usingProxyTunnel) "$requestsRouted" else if (sessionState.isRunning) "Direct" else "0",
                    subtitle = if (sessionState.localTunnelPort != null) {
                        "127.0.0.1:${sessionState.localTunnelPort}"
                    } else {
                        "Tunnel idle"
                    },
                    accentColor = VioletNode,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Proxy Pool Mode Selector (Rotating vs Single 1x Use)
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Proxy Pool Mode",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Manage Pools",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricCyan,
                            modifier = Modifier.clickable { onNavigateToProxies() }
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (settings.proxyPoolMode == ProxyPoolMode.ROTATING) {
                            "Rotating mode keeps reusing your rotating gateway proxies across every browser & rotation."
                        } else {
                            "Single mode uses each proxy 1 time only — moves used proxies to Used, and auto-closes extra browsers when Single proxies finish."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ProxyPoolMode.entries.forEach { mode ->
                            val selected = settings.proxyPoolMode == mode
                            val countText = if (mode == ProxyPoolMode.ROTATING) {
                                "${rotatingLive.size} Live"
                            } else {
                                "${singleLive.size} Unused • $usedCount Used"
                            }
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !sessionState.isRunning) {
                                        onProxyPoolModeSelect(mode)
                                    }
                                    .testTag("pool_mode_${mode.name.lowercase()}"),
                                color = if (selected) ElectricCyanContainer else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = countText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Target Link(s) Input Card (Single or Bulk)
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = "Target URLs",
                                tint = ElectricCyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Target Links (Single / Bulk)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        StatusPill(
                            label = when (parsedLinks.size) {
                                0 -> "0 Links"
                                1 -> "1 Link"
                                else -> "${parsedLinks.size} Links • Random"
                            },
                            color = if (parsedLinks.isNotEmpty()) EmeraldLive else AmberPulse,
                            containerColor = if (parsedLinks.isNotEmpty()) EmeraldContainer else AmberContainer,
                            dot = false
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Enter 1 link or paste 100+ links (1 per line). Each browser picks a random link on start & rotation.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = {
                            urlDraft = it
                            onUrlChange(it)
                        },
                        enabled = !sessionState.isRunning,
                        singleLine = false,
                        minLines = 2,
                        maxLines = 6,
                        label = { Text("Website URL(s) — 1 per line") },
                        placeholder = { Text("https://example.com\nhttps://example.com/page-2\nhttps://example.com/page-3") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Language,
                                contentDescription = null
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Default
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricCyan,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_url_input")
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clipText = clipboardManager.getText()?.text.orEmpty()
                                if (clipText.isNotBlank()) {
                                    val updated = if (urlDraft.isBlank()) {
                                        clipText
                                    } else {
                                        urlDraft.trimEnd() + "\n" + clipText
                                    }
                                    urlDraft = updated
                                    onUrlChange(updated)
                                }
                            },
                            enabled = !sessionState.isRunning,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = "Paste bulk links",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste Bulk Links", style = MaterialTheme.typography.labelMedium)
                        }

                        if (urlDraft.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    urlDraft = ""
                                    onUrlChange("")
                                },
                                enabled = !sessionState.isRunning,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                border = BorderStroke(1.dp, CoralDead.copy(alpha = 0.5f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralDead)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "Clear links",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Organic Traffic Source (Analytics Referrer)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Paste article links above and choose where traffic comes from so Analytics reports that source.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    ExposedDropdownMenuBox(
                        expanded = trafficSourceExpanded && !sessionState.isRunning,
                        onExpandedChange = {
                            if (!sessionState.isRunning) {
                                trafficSourceExpanded = !trafficSourceExpanded
                            }
                        }
                    ) {
                        OutlinedTextField(
                            value = "${settings.trafficSource.label} (${settings.trafficSource.analyticsChannel})",
                            onValueChange = {},
                            readOnly = true,
                            enabled = !sessionState.isRunning,
                            label = { Text("Traffic Source") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.TravelExplore,
                                    contentDescription = "Traffic Source",
                                    tint = EmeraldLive
                                )
                            },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(
                                    expanded = trafficSourceExpanded && !sessionState.isRunning
                                )
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = ElectricCyan,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .testTag("traffic_source_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = trafficSourceExpanded && !sessionState.isRunning,
                            onDismissRequest = { trafficSourceExpanded = false }
                        ) {
                            TrafficSource.entries.forEach { source ->
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = source.label,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = if (source == settings.trafficSource) FontWeight.Bold else FontWeight.Normal,
                                                color = if (source == settings.trafficSource) ElectricCyan else MaterialTheme.colorScheme.onSurface
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(
                                                text = source.analyticsChannel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    onClick = {
                                        onTrafficSourceSelect(source)
                                        trafficSourceExpanded = false
                                    },
                                    modifier = Modifier.testTag("traffic_source_option_${source.name.lowercase()}")
                                )
                            }
                        }
                    }

                    if (settings.trafficSource != TrafficSource.DIRECT) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto UTM Tags (GA4 Realtime)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (settings.autoUtmEnabled) {
                                        "Adds utm_source=${settings.trafficSource.utmSource}, utm_medium=${settings.trafficSource.utmMedium}, utm_campaign=${settings.trafficSource.utmCampaign} so Realtime won't show (not set)."
                                    } else {
                                        "Uses HTTP Referrer only (GA4 Realtime First user * may show (not set) until processed)."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = settings.autoUtmEnabled,
                                onCheckedChange = onAutoUtmChange,
                                enabled = !sessionState.isRunning,
                                modifier = Modifier.testTag("auto_utm_switch")
                            )
                        }
                    }
                }
            }
        }

        // Video Link(s) Input Card (Optional — Rumble / Video)
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OndemandVideo,
                                contentDescription = "Video URLs",
                                tint = VioletNode,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Video Links (Rumble / Video)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        StatusPill(
                            label = when (parsedVideoLinks.size) {
                                0 -> "0 Videos"
                                1 -> "1 Video"
                                else -> "${parsedVideoLinks.size} Videos • Random"
                            },
                            color = if (parsedVideoLinks.isNotEmpty()) VioletNode else MaterialTheme.colorScheme.onSurfaceVariant,
                            containerColor = if (parsedVideoLinks.isNotEmpty()) VioletContainer else MaterialTheme.colorScheme.surfaceVariant,
                            dot = false
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Optional: Paste 1 or more video links (e.g. Rumble). Runs alongside website links with muted auto-play and watch dwell.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = videoUrlDraft,
                        onValueChange = {
                            videoUrlDraft = it
                            onVideoUrlChange(it)
                        },
                        enabled = !sessionState.isRunning,
                        singleLine = false,
                        minLines = 2,
                        maxLines = 5,
                        label = { Text("Video URL(s) — 1 per line") },
                        placeholder = { Text("https://rumble.com/v...\nhttps://rumble.com/v...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Default
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VioletNode,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("video_url_input")
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clipText = clipboardManager.getText()?.text.orEmpty()
                                if (clipText.isNotBlank()) {
                                    val updated = if (videoUrlDraft.isBlank()) {
                                        clipText
                                    } else {
                                        videoUrlDraft.trimEnd() + "\n" + clipText
                                    }
                                    videoUrlDraft = updated
                                    onVideoUrlChange(updated)
                                }
                            },
                            enabled = !sessionState.isRunning,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("paste_video_links_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = "Paste video links",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste Video Links", style = MaterialTheme.typography.labelMedium)
                        }

                        if (videoUrlDraft.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    videoUrlDraft = ""
                                    onVideoUrlChange("")
                                },
                                enabled = !sessionState.isRunning,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                border = BorderStroke(1.dp, CoralDead.copy(alpha = 0.5f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralDead),
                                modifier = Modifier.testTag("clear_video_links_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "Clear video links",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = videoViewsDraft,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(7)
                            videoViewsDraft = digits
                            val parsedViews = digits.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 0
                            onTargetVideoViewsChange(parsedViews)
                        },
                        enabled = !sessionState.isRunning,
                        singleLine = true,
                        label = { Text("Target Video Views (0 = Unlimited)") },
                        placeholder = { Text("e.g. 100, 200, 10000") },
                        supportingText = {
                            Text("Auto-stops when completed video views reach this target.")
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VioletNode,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_video_views_input")
                    )

                    if (sessionState.videoViewsCompleted > 0 || (sessionState.isRunning && parsedVideoLinks.isNotEmpty())) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            color = VioletContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, VioletNode.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val target = sessionState.targetVideoViews
                                val label = if (target > 0) {
                                    "Video Views: ${sessionState.videoViewsCompleted} / $target"
                                } else {
                                    "Video Views: ${sessionState.videoViewsCompleted} (Unlimited)"
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val statusText = when {
                                    target > 0 && sessionState.videoViewsCompleted >= target -> "Done"
                                    sessionState.isRunning -> "Running"
                                    else -> "Stopped"
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (statusText == "Done") EmeraldLive else VioletNode,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))

                    val activeVideoMin = settings.videoWatchDurationMinutes.coerceIn(1, 30)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Timer,
                                contentDescription = "Video browser timer",
                                tint = VioletNode,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Video Browser Timer",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        StatusPill(
                            label = "$activeVideoMin min",
                            color = VioletNode,
                            containerColor = VioletContainer,
                            dot = false
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Separate timer for video browsers: closes after $activeVideoMin min and opens a new browser automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(1, 2, 3, 5, 10, 15).forEach { presetMin ->
                            val isSelected = activeVideoMin == presetMin
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !sessionState.isRunning) {
                                        onVideoWatchDurationChange(presetMin)
                                    }
                                    .testTag("video_timer_preset_$presetMin"),
                                color = if (isSelected) VioletContainer else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) VioletNode else MaterialTheme.colorScheme.outline
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "${presetMin}m",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) VioletNode else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Slider(
                        value = activeVideoMin.toFloat(),
                        onValueChange = { onVideoWatchDurationChange(it.roundToInt().coerceIn(1, 30)) },
                        valueRange = 1f..30f,
                        steps = 28,
                        enabled = !sessionState.isRunning,
                        colors = SliderDefaults.colors(
                            thumbColor = VioletNode,
                            activeTrackColor = VioletNode,
                            inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.testTag("video_timer_slider")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "1 min",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "30 min",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Browser Profile Count Selector (5 / 10 / 20)
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "Browser count",
                            tint = EmeraldLive,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Concurrent Browsers",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Each browser gets a unique random User-Agent, Canvas, WebGL, Screen Size & Device ID.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        listOf(5, 10, 20).forEach { count ->
                            val selected = settings.profileCount == count
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !sessionState.isRunning) {
                                        onProfileCountSelect(count)
                                    }
                                    .testTag("profile_count_$count"),
                                color = if (selected) ElectricCyanContainer else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline
                                )
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "$count",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Browsers",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = if (liveProxies.isNotEmpty()) EmeraldLive else AmberPulse,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Direct Fallback (if 0 Live Proxies)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (settings.proxyPoolMode == ProxyPoolMode.SINGLE && liveProxies.isNotEmpty()) {
                                        "Single mode closes extra browsers instead of using device IP"
                                    } else if (liveProxies.isNotEmpty()) {
                                        "Using ${liveProxies.size} verified proxies automatically"
                                    } else {
                                        "Allows running browsers without live proxies"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = settings.allowDirectFallback,
                            onCheckedChange = onDirectFallbackChange,
                            enabled = !sessionState.isRunning
                        )
                    }
                }
            }
        }

        // Engagement & Bounce Rate Target Card (Default: 97.1% Engaged / 2.9% Bounce)
        item {
            val activeTenths = settings.targetBounceRateTenths.coerceIn(0, 350)
            val bounceStr = String.format(Locale.US, "%.1f%%", activeTenths / 10f)
            val engageStr = String.format(Locale.US, "%.1f%%", (1000 - activeTenths) / 10f)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.TrendingUp,
                                contentDescription = "Engagement target",
                                tint = EmeraldLive,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Engagement & Bounce",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        StatusPill(
                            label = "$engageStr Eng • $bounceStr Bounce",
                            color = EmeraldLive,
                            containerColor = EmeraldContainer,
                            dot = false
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Organic GA4 pacing (75%–85% Engagement • 15%–25% Bounce sweet spot): engaged visitors read 20s–3.5m with natural scrolls & hops, while $bounceStr perform a <8s single-page bounce.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val presets = listOf(
                            200 to "80% / 20%",
                            150 to "85% / 15%",
                            250 to "75% / 25%",
                            29 to "97.1% / 2.9%"
                        )
                        presets.forEach { (presetTenths, label) ->
                            val isSelected = activeTenths == presetTenths
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !sessionState.isRunning) {
                                        onTargetBounceRateChange(presetTenths)
                                    }
                                    .testTag("bounce_preset_$presetTenths"),
                                color = if (isSelected) EmeraldContainer else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) EmeraldLive else MaterialTheme.colorScheme.outline
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 9.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) EmeraldLive else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Slider(
                        value = activeTenths.toFloat(),
                        onValueChange = { onTargetBounceRateChange(it.toInt().coerceIn(0, 350)) },
                        valueRange = 0f..350f,
                        enabled = !sessionState.isRunning,
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricCyan,
                            activeTrackColor = EmeraldLive,
                            inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.testTag("bounce_rate_slider")
                    )

                    if (sessionState.isRunning || sessionState.completedSessionsCount > 0) {
                        Spacer(modifier = Modifier.height(4.dp))
                        val liveEngStr = String.format(Locale.US, "%.1f%%", sessionState.actualEngagementRatePercent)
                        val liveBounceStr = String.format(Locale.US, "%.1f%%", sessionState.actualBounceRatePercent)
                        Surface(
                            color = ElectricCyanContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Live: ${sessionState.engagedSessionsCount} Engaged • ${sessionState.bouncedSessionsCount} Bounced",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "$liveEngStr / $liveBounceStr",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = EmeraldLive,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Average Session Duration (1 - 10 min) Card
        item {
            val activeMinutes = settings.avgSessionDurationMinutes.coerceIn(1, 10)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = "Average session duration",
                                tint = ElectricCyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Average Session Duration",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        StatusPill(
                            label = "$activeMinutes min avg",
                            color = ElectricCyan,
                            containerColor = ElectricCyanContainer,
                            dot = false
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Set target average session duration between 1 min and 10 min; engaged reading & scroll pacing scales automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(1, 3, 5, 8, 10).forEach { presetMin ->
                            val isSelected = activeMinutes == presetMin
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !sessionState.isRunning) {
                                        onAvgSessionDurationChange(presetMin)
                                    }
                                    .testTag("avg_duration_preset_$presetMin"),
                                color = if (isSelected) ElectricCyanContainer else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) ElectricCyan else MaterialTheme.colorScheme.outline
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 9.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "${presetMin}m",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) ElectricCyan else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Slider(
                        value = activeMinutes.toFloat(),
                        onValueChange = { onAvgSessionDurationChange(it.roundToInt().coerceIn(1, 10)) },
                        valueRange = 1f..10f,
                        steps = 8,
                        enabled = !sessionState.isRunning,
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricCyan,
                            activeTrackColor = ElectricCyan,
                            inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.testTag("avg_duration_slider")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "1 min",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "10 min",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Custom Cookies System Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cookie,
                                contentDescription = "Cookies System",
                                tint = AmberPulse,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Custom Cookies System",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (settings.cookiesEnabled && parsedCookies.isNotEmpty()) {
                                        "${parsedCookies.size} cookie(s) active per browser"
                                    } else if (parsedCookies.isNotEmpty()) {
                                        "${parsedCookies.size} saved (toggle on to inject)"
                                    } else {
                                        "Optional: add JSON, key=value, or Netscape cookies"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = settings.cookiesEnabled,
                            onCheckedChange = onCookiesToggle,
                            modifier = Modifier.testTag("cookies_enabled_switch")
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            label = if (settings.cookiesEnabled) {
                                "${parsedCookies.size} Cookies Active"
                            } else {
                                "${parsedCookies.size} Cookies Saved"
                            },
                            color = if (settings.cookiesEnabled && parsedCookies.isNotEmpty()) EmeraldLive else ElectricCyan,
                            containerColor = if (settings.cookiesEnabled && parsedCookies.isNotEmpty()) EmeraldContainer else ElectricCyanContainer,
                            dot = false
                        )

                        OutlinedButton(
                            onClick = { showCookiesDialog = true },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("open_cookies_dialog_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cookie,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (parsedCookies.isEmpty()) "Add Cookies" else "Edit Cookies",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }

        // Primary START / STOP Button
        item {
            val isRunning = sessionState.isRunning
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onToggleStartStop()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .testTag("start_stop_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) CoralDead else ElectricCyan,
                    contentColor = if (isRunning) Color.White else Color(0xFF0A0E17)
                )
            ) {
                Icon(
                    imageVector = if (isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (isRunning) "Stop" else "Start",
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isRunning) {
                        "STOP ALL BROWSERS (${sessionState.totalRotations} ROTATED)"
                    } else {
                        "START ${settings.profileCount} BROWSERS"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Automation Pipeline Summary Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            tint = VioletNode,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Cycle Behavior",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    val explorerCount = ((settings.profileCount * 2) / 5).coerceAtLeast(1)
                    val engPct = String.format(Locale.US, "%.1f%%", settings.targetEngagementPercent)
                    val bncPct = String.format(Locale.US, "%.1f%%", settings.targetBouncePercent)
                    Text(
                        text = "1. Open ${settings.profileCount} browsers ($explorerCount Article Explorers + organic Brief/Standard/Deep Readers).\n" +
                            "2. Paces traffic smoothly around $engPct Engagement & $bncPct Bounce: engaged visitors read 20s–3.5m with natural scrolls, pauses, internal page hops, and GA4 unload flush; ~$bncPct exit in 3–6s as natural bounces.\n" +
                            "3. Each finished browser immediately rotates to a fresh IP, UA, Canvas, WebGL, Screen Size & URL.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Live Session Logs
        if (sessionState.logs.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = ElectricCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Session Activity Log",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            items(sessionState.logs.take(12)) { log ->
                val timeStr = remember(log.timestampMs) {
                    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestampMs))
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (log.isWarning) AmberContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (log.isWarning) AmberPulse.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = timeStr,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = log.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    if (showCookiesDialog) {
        CookiesEditorDialog(
            title = "Custom Cookies Manager",
            subtitle = "Add cookies in JSON, Netscape, or key=value format. Loaded isolated inside each browser.",
            initialText = settings.rawCookies,
            confirmLabel = "Save & Apply",
            onDismiss = { showCookiesDialog = false },
            onConfirm = { raw ->
                onSaveCookies(raw)
                showCookiesDialog = false
            }
        )
    }
}
