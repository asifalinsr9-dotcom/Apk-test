package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.ProxyCategory
import com.example.data.ProxyEntity
import com.example.data.ProxyPoolMode
import com.example.data.ProxyProtocol
import com.example.data.ProxyStatus
import com.example.network.ProxyChecker
import com.example.ui.components.StatusPill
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

private enum class ProxySectionTab(val label: String) {
    ROTATING("Rotating"),
    SINGLE("Single"),
    USED("Used")
}

@Composable
fun ProxiesScreen(
    proxies: List<ProxyEntity>,
    activePoolMode: ProxyPoolMode,
    isCheckingAll: Boolean,
    onSelectPoolMode: (ProxyPoolMode) -> Unit,
    onAddSingleProxy: (host: String, port: String, protocol: ProxyProtocol, user: String, pass: String, category: ProxyCategory) -> Unit,
    onAddBulkProxies: (rawText: String, defaultProtocol: ProxyProtocol, category: ProxyCategory) -> Unit,
    onCheckProxy: (ProxyEntity) -> Unit,
    onCheckAll: (ProxyCategory?) -> Unit,
    onDeleteProxy: (Long) -> Unit,
    onClearDead: (ProxyCategory?) -> Unit,
    onClearUsed: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedSection by rememberSaveable {
        mutableStateOf(
            if (activePoolMode == ProxyPoolMode.SINGLE) ProxySectionTab.SINGLE else ProxySectionTab.ROTATING
        )
    }
    var showAddDialog by remember { mutableStateOf(false) }

    val rotatingProxies = remember(proxies) {
        proxies.filter { it.categoryEnum == ProxyCategory.ROTATING && !it.isUsed }
    }
    val singleProxies = remember(proxies) {
        proxies.filter { it.categoryEnum == ProxyCategory.SINGLE && !it.isUsed }
    }
    val usedProxies = remember(proxies) {
        proxies.filter { it.isUsed }.sortedByDescending { it.usedAt ?: 0L }
    }

    val rotatingLive = remember(rotatingProxies) { rotatingProxies.count { it.statusEnum == ProxyStatus.LIVE } }
    val singleLive = remember(singleProxies) { singleProxies.count { it.statusEnum == ProxyStatus.LIVE } }

    val displayedProxies = when (selectedSection) {
        ProxySectionTab.ROTATING -> rotatingProxies
        ProxySectionTab.SINGLE -> singleProxies
        ProxySectionTab.USED -> usedProxies
    }
    val activeCategory = when (selectedSection) {
        ProxySectionTab.ROTATING -> ProxyCategory.ROTATING
        ProxySectionTab.SINGLE, ProxySectionTab.USED -> ProxyCategory.SINGLE
    }
    val deadInSectionCount = remember(displayedProxies, selectedSection) {
        if (selectedSection == ProxySectionTab.USED) 0
        else displayedProxies.count { it.statusEnum == ProxyStatus.DEAD }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Top Action Bar + 3-Section Tabs
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Proxy Pool",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$rotatingLive Rotating Live • $singleLive Single Live • ${usedProxies.size} Used",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { showAddDialog = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCyan,
                            contentColor = Color(0xFF0A0E17)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("add_proxy_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add Proxy", modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Proxy", fontWeight = FontWeight.SemiBold)
                    }
                }

                // 3 Separate Sections: Rotating | Single | Used
                TabRow(
                    selectedTabIndex = selectedSection.ordinal,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = ElectricCyan,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                ) {
                    ProxySectionTab.entries.forEach { tab ->
                        val count = when (tab) {
                            ProxySectionTab.ROTATING -> rotatingProxies.size
                            ProxySectionTab.SINGLE -> singleProxies.size
                            ProxySectionTab.USED -> usedProxies.size
                        }
                        Tab(
                            selected = selectedSection == tab,
                            onClick = { selectedSection = tab },
                            modifier = Modifier.testTag("proxy_section_${tab.name.lowercase()}"),
                            text = {
                                Text(
                                    text = "${tab.label} ($count)",
                                    maxLines = 1,
                                    fontWeight = if (selectedSection == tab) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        )
                    }
                }

                if (selectedSection == ProxySectionTab.USED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f),
                            color = AmberContainer.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, AmberPulse.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = AmberPulse,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Used Single proxies are locked forever & never reused.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (usedProxies.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onClearUsed,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, CoralDead.copy(alpha = 0.5f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralDead),
                                modifier = Modifier.testTag("clear_used_proxies_button")
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear Used")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onCheckAll(activeCategory) },
                            enabled = displayedProxies.isNotEmpty() && !isCheckingAll,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("check_all_proxies_button")
                        ) {
                            if (isCheckingAll) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = ElectricCyan
                                )
                            } else {
                                Icon(Icons.Rounded.WifiFind, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isCheckingAll) "Checking..." else "Check ${selectedSection.label} Live")
                        }

                        if (deadInSectionCount > 0) {
                            OutlinedButton(
                                onClick = { onClearDead(activeCategory) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, CoralDead.copy(alpha = 0.5f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralDead)
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear Dead")
                            }
                        }
                    }

                    val targetModeForTab = if (selectedSection == ProxySectionTab.SINGLE) {
                        ProxyPoolMode.SINGLE
                    } else {
                        ProxyPoolMode.ROTATING
                    }
                    val isTabActiveForRunner = activePoolMode == targetModeForTab
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !isTabActiveForRunner) {
                                onSelectPoolMode(targetModeForTab)
                            }
                            .testTag("active_runner_pool_banner"),
                        color = if (isTabActiveForRunner) EmeraldContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isTabActiveForRunner) EmeraldLive.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isTabActiveForRunner) {
                                    "Runner Active Pool: ${targetModeForTab.label} (1 proxy per browser)"
                                } else {
                                    "Runner is currently set to ${activePoolMode.label}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isTabActiveForRunner) EmeraldLive else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!isTabActiveForRunner) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Use ${selectedSection.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricCyan,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        if (displayedProxies.isEmpty()) {
            val (emptyTitle, emptyDesc, emptyIcon) = when (selectedSection) {
                ProxySectionTab.ROTATING -> Triple(
                    "No Rotating Proxies Added",
                    "Add rotating gateway proxies (like Webshare -rotate). They keep rotating fresh IPs across every browser tab & cycle without expiring.",
                    Icons.Rounded.Autorenew
                )
                ProxySectionTab.SINGLE -> Triple(
                    "No Unused Single Proxies",
                    "Add 1x-use single proxies here. As soon as a single proxy is used for traffic, it moves to the Used section automatically and is never reused.",
                    Icons.Rounded.Dns
                )
                ProxySectionTab.USED -> Triple(
                    "No Used Proxies Yet",
                    "Single proxies consumed by browser sessions automatically move here so they are never used a second time.",
                    Icons.Rounded.History
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    color = ElectricCyanContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.size(68.dp)
                ) {
                    Icon(
                        imageVector = emptyIcon,
                        contentDescription = emptyTitle,
                        tint = ElectricCyan,
                        modifier = Modifier.padding(18.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = emptyTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = emptyDesc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (selectedSection != ProxySectionTab.USED) {
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        onClick = { showAddDialog = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCyan,
                            contentColor = Color(0xFF0A0E17)
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add ${activeCategory.label}")
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(displayedProxies, key = { it.id }) { proxy ->
                    ProxyItemCard(
                        proxy = proxy,
                        onCheck = { onCheckProxy(proxy) },
                        onDelete = { onDeleteProxy(proxy.id) }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddProxyDialog(
            initialCategory = activeCategory,
            onDismiss = { showAddDialog = false },
            onAddSingle = { host, port, proto, user, pass, category ->
                onAddSingleProxy(host, port, proto, user, pass, category)
                selectedSection = if (category == ProxyCategory.ROTATING) ProxySectionTab.ROTATING else ProxySectionTab.SINGLE
                showAddDialog = false
            },
            onAddBulk = { text, proto, category ->
                onAddBulkProxies(text, proto, category)
                selectedSection = if (category == ProxyCategory.ROTATING) ProxySectionTab.ROTATING else ProxySectionTab.SINGLE
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun ProxyItemCard(
    proxy: ProxyEntity,
    onCheck: () -> Unit,
    onDelete: () -> Unit
) {
    val protocolColor = when (proxy.protocolEnum) {
        ProxyProtocol.HTTP -> ElectricCyan
        ProxyProtocol.HTTPS -> EmeraldLive
        ProxyProtocol.SOCKS5 -> VioletNode
    }
    val protocolBg = when (proxy.protocolEnum) {
        ProxyProtocol.HTTP -> ElectricCyanContainer
        ProxyProtocol.HTTPS -> EmeraldContainer
        ProxyProtocol.SOCKS5 -> VioletContainer
    }

    val (statusLabel, statusColor, statusBg) = if (proxy.isUsed) {
        Triple("USED • LOCKED", AmberPulse, AmberContainer)
    } else {
        when (proxy.statusEnum) {
            ProxyStatus.LIVE -> Triple(
                "LIVE • ${proxy.latencyMs ?: 0}ms",
                EmeraldLive,
                EmeraldContainer
            )
            ProxyStatus.DEAD -> Triple(
                "DEAD",
                CoralDead,
                CoralContainer
            )
            ProxyStatus.CHECKING -> Triple(
                "CHECKING",
                AmberPulse,
                AmberContainer
            )
            ProxyStatus.UNCHECKED -> Triple(
                "UNCHECKED",
                MaterialTheme.colorScheme.onSurfaceVariant,
                MaterialTheme.colorScheme.surfaceVariant
            )
        }
    }

    val usedTimeFormatted = remember(proxy.usedAt) {
        proxy.usedAt?.let { ts ->
            SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US).format(Date(ts))
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            if (proxy.isUsed) AmberPulse.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    StatusPill(
                        label = proxy.protocolEnum.label,
                        color = protocolColor,
                        containerColor = protocolBg,
                        dot = false
                    )
                    StatusPill(
                        label = if (proxy.categoryEnum == ProxyCategory.ROTATING) "ROTATING" else "1x SINGLE",
                        color = if (proxy.categoryEnum == ProxyCategory.ROTATING) VioletNode else ElectricCyan,
                        containerColor = if (proxy.categoryEnum == ProxyCategory.ROTATING) VioletContainer else ElectricCyanContainer,
                        dot = false
                    )
                    Text(
                        text = proxy.endpointDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                StatusPill(
                    label = statusLabel,
                    color = statusColor,
                    containerColor = statusBg
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (proxy.isUsed) {
                        Text(
                            text = buildString {
                                append("Used")
                                if (!usedTimeFormatted.isNullOrBlank()) append(" $usedTimeFormatted")
                                if (!proxy.exitIp.isNullOrBlank()) append(" • IP: ${proxy.exitIp}")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = AmberPulse,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (!proxy.exitIp.isNullOrBlank()) {
                        val geoBadge = remember(proxy.exitIp) {
                            ProxyChecker.getCachedIpGeo(proxy.exitIp)?.summaryBadge?.takeIf { it.isNotBlank() }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldLive,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Exit IP: ${proxy.exitIp}${geoBadge?.let { " ($it)" } ?: ""}",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldLive,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else if (!proxy.lastError.isNullOrBlank()) {
                        Text(
                            text = proxy.lastError,
                            style = MaterialTheme.typography.labelSmall,
                            color = CoralDead,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (proxy.username.isNotEmpty()) {
                        Text(
                            text = "Auth: ${proxy.username}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "Tap check to verify live status",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!proxy.isUsed) {
                        IconButton(
                            onClick = onCheck,
                            enabled = proxy.statusEnum != ProxyStatus.CHECKING
                        ) {
                            if (proxy.statusEnum == ProxyStatus.CHECKING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = AmberPulse
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Verify Proxy",
                                    tint = ElectricCyan
                                )
                            }
                        }
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete Proxy",
                            tint = CoralDead
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddProxyDialog(
    initialCategory: ProxyCategory,
    onDismiss: () -> Unit,
    onAddSingle: (host: String, port: String, protocol: ProxyProtocol, user: String, pass: String, category: ProxyCategory) -> Unit,
    onAddBulk: (rawText: String, defaultProtocol: ProxyProtocol, category: ProxyCategory) -> Unit
) {
    var modeTab by remember { mutableIntStateOf(0) }
    var selectedCategory by remember { mutableStateOf(initialCategory) }
    var userLockedCategory by remember { mutableStateOf(false) }
    var selectedProtocol by remember { mutableStateOf(ProxyProtocol.HTTP) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var bulkText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = "Add Proxy",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Category Selector: Rotating Proxy vs Single Proxy (1x Use)
                Text(
                    text = "Proxy Section",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProxyCategory.entries.forEach { category ->
                        val selected = selectedCategory == category
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    userLockedCategory = true
                                    selectedCategory = category
                                }
                                .testTag("category_${category.name.lowercase()}"),
                            color = if (selected) VioletContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) VioletNode else MaterialTheme.colorScheme.outline
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = category.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) VioletNode else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                TabRow(
                    selectedTabIndex = modeTab,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = ElectricCyan
                ) {
                    Tab(
                        selected = modeTab == 0,
                        onClick = { modeTab = 0 },
                        text = { Text("Single Entry") }
                    )
                    Tab(
                        selected = modeTab == 1,
                        onClick = { modeTab = 1 },
                        text = { Text("Bulk List") }
                    )
                }

                // Protocol Chips (HTTP, HTTPS, SOCKS5)
                Text(
                    text = if (modeTab == 0) "Proxy Protocol" else "Default Protocol (if omitted)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProxyProtocol.entries.forEach { proto ->
                        val selected = selectedProtocol == proto
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectedProtocol = proto }
                                .testTag("protocol_${proto.name.lowercase()}"),
                            color = if (selected) ElectricCyanContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) ElectricCyan else MaterialTheme.colorScheme.outline
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = proto.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                if (modeTab == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it },
                            label = { Text("Host / IP") },
                            placeholder = { Text("192.168.1.1") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1.7f)
                                .testTag("proxy_host_input")
                        )
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Port") },
                            placeholder = { Text("8080") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("proxy_port_input")
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = username,
                            onValueChange = { next ->
                                username = next
                                if (!userLockedCategory && next.contains("-rotate", ignoreCase = true)) {
                                    selectedCategory = ProxyCategory.ROTATING
                                }
                            },
                            label = { Text("User (Optional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Pass (Optional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = bulkText,
                        onValueChange = { next ->
                            bulkText = next
                            if (!userLockedCategory && next.contains("-rotate", ignoreCase = true)) {
                                selectedCategory = ProxyCategory.ROTATING
                            }
                        },
                        label = { Text("Paste Proxies (1 per line)") },
                        placeholder = {
                            Text("p.webshare.io:80:user:pass\nsocks5://user:pass@1.2.3.4:1080\n9.10.11.12:8080")
                        },
                        minLines = 4,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (modeTab == 0) {
                        onAddSingle(host, port, selectedProtocol, username, password, selectedCategory)
                    } else {
                        onAddBulk(bulkText, selectedProtocol, selectedCategory)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricCyan,
                    contentColor = Color(0xFF0A0E17)
                ),
                modifier = Modifier.testTag("confirm_add_proxy_button")
            ) {
                Text("Add & Verify")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
