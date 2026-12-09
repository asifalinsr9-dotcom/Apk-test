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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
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
import com.example.data.ProxyEntity
import com.example.data.ProxyProtocol
import com.example.data.ProxyStatus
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

@Composable
fun ProxiesScreen(
    proxies: List<ProxyEntity>,
    isCheckingAll: Boolean,
    onAddSingleProxy: (host: String, port: String, protocol: ProxyProtocol, user: String, pass: String) -> Unit,
    onAddBulkProxies: (rawText: String, defaultProtocol: ProxyProtocol) -> Unit,
    onCheckProxy: (ProxyEntity) -> Unit,
    onCheckAll: () -> Unit,
    onDeleteProxy: (Long) -> Unit,
    onClearDead: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAddDialog by remember { mutableStateOf(false) }

    val liveCount = remember(proxies) { proxies.count { it.statusEnum == ProxyStatus.LIVE } }
    val deadCount = remember(proxies) { proxies.count { it.statusEnum == ProxyStatus.DEAD } }

    Column(modifier = modifier.fillMaxSize()) {
        // Top Action Bar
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
                    Column {
                        Text(
                            text = "Proxy Pool",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$liveCount Live • $deadCount Dead • ${proxies.size} Total",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onCheckAll,
                        enabled = proxies.isNotEmpty() && !isCheckingAll,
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
                        Text(if (isCheckingAll) "Checking..." else "Check All Live")
                    }

                    if (deadCount > 0) {
                        OutlinedButton(
                            onClick = onClearDead,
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
            }
        }

        if (proxies.isEmpty()) {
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
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = "No proxies",
                        tint = ElectricCyan,
                        modifier = Modifier.padding(18.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "No Proxies Added Yet",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Add HTTP, HTTPS, or SOCKS5 proxies (single or bulk list). ProxyPulse verifies live status, latency, and exit IP automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                    Text("Add HTTP / HTTPS / SOCKS5 Proxy")
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(proxies, key = { it.id }) { proxy ->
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
            onDismiss = { showAddDialog = false },
            onAddSingle = { host, port, proto, user, pass ->
                onAddSingleProxy(host, port, proto, user, pass)
                showAddDialog = false
            },
            onAddBulk = { text, proto ->
                onAddBulkProxies(text, proto)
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

    val (statusLabel, statusColor, statusBg) = when (proxy.statusEnum) {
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

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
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
                    Text(
                        text = proxy.endpointDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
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
                    if (!proxy.exitIp.isNullOrBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldLive,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Exit IP: ${proxy.exitIp}",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldLive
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
    onDismiss: () -> Unit,
    onAddSingle: (host: String, port: String, protocol: ProxyProtocol, user: String, pass: String) -> Unit,
    onAddBulk: (rawText: String, defaultProtocol: ProxyProtocol) -> Unit
) {
    var modeTab by remember { mutableIntStateOf(0) }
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
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TabRow(
                    selectedTabIndex = modeTab,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = ElectricCyan
                ) {
                    Tab(
                        selected = modeTab == 0,
                        onClick = { modeTab = 0 },
                        text = { Text("Single") }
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
                            onValueChange = { username = it },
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
                        onValueChange = { bulkText = it },
                        label = { Text("Paste Proxies (1 per line)") },
                        placeholder = {
                            Text("socks5://user:pass@1.2.3.4:1080\nhttps://5.6.7.8:443\n9.10.11.12:8080")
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
                        onAddSingle(host, port, selectedProtocol, username, password)
                    } else {
                        onAddBulk(bulkText, selectedProtocol)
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
