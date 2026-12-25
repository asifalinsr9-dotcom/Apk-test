package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockReset
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.auth.LicenseKey
import com.example.auth.UiState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CarbonElevated
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.CoralContainer
import com.example.ui.theme.CoralDead
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.ObsidianBg
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
fun AdminKeysOverlay(
    licensesState: UiState<List<LicenseKey>>,
    actionMessage: String?,
    onCreateKey: (customKey: String, label: String, expiryDays: String) -> Unit,
    onToggleStatus: (LicenseKey) -> Unit,
    onResetDevice: (LicenseKey) -> Unit,
    onDeleteKey: (LicenseKey) -> Unit,
    onDismissMessage: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    val clipboard = LocalClipboardManager.current
    var labelInput by remember { mutableStateOf("") }
    var customKeyInput by remember { mutableStateOf("") }
    var expiryDaysInput by remember { mutableStateOf("30") }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = ObsidianBg
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CarbonSurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("admin_keys_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Column {
                        Text(
                            text = "License Keys Admin",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Synced live with Firebase & Website Dashboard",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!actionMessage.isNullOrBlank()) {
                Surface(
                    color = ElectricCyanContainer,
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.4f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = actionMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = ElectricCyan,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = onDismissMessage,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text("OK", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = CarbonSurface),
                        border = BorderStroke(1.dp, BorderHairline)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Create Single-Device Key",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = ElectricCyan
                            )
                            OutlinedTextField(
                                value = labelInput,
                                onValueChange = { labelInput = it },
                                label = { Text("Client / User Label") },
                                placeholder = { Text("e.g. Client Ahmad") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = ElectricCyan,
                                    unfocusedBorderColor = BorderHairline,
                                    focusedContainerColor = CarbonElevated,
                                    unfocusedContainerColor = CarbonElevated
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("admin_label_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customKeyInput,
                                    onValueChange = { customKeyInput = it.uppercase() },
                                    label = { Text("Custom Key (Optional)") },
                                    placeholder = { Text("Auto PP-XXXX") },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = ElectricCyan,
                                        unfocusedBorderColor = BorderHairline,
                                        focusedContainerColor = CarbonElevated,
                                        unfocusedContainerColor = CarbonElevated
                                    ),
                                    modifier = Modifier
                                        .weight(1.4f)
                                        .testTag("admin_custom_key_input")
                                )
                                OutlinedTextField(
                                    value = expiryDaysInput,
                                    onValueChange = { expiryDaysInput = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("Days") },
                                    placeholder = { Text("Lifetime") },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = ElectricCyan,
                                        unfocusedBorderColor = BorderHairline,
                                        focusedContainerColor = CarbonElevated,
                                        unfocusedContainerColor = CarbonElevated
                                    ),
                                    modifier = Modifier
                                        .weight(0.8f)
                                        .testTag("admin_expiry_days_input")
                                )
                            }
                            Button(
                                onClick = {
                                    onCreateKey(customKeyInput, labelInput, expiryDaysInput)
                                    labelInput = ""
                                    customKeyInput = ""
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ElectricCyan,
                                    contentColor = ObsidianBg
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("admin_create_key_button")
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "Create key")
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Generate License Key", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                when (licensesState) {
                    is UiState.Loading -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = ElectricCyan)
                            }
                        }
                    }

                    is UiState.Error -> {
                        item {
                            Surface(
                                color = CoralContainer,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = licensesState.message,
                                    color = CoralDead,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    }

                    is UiState.Success -> {
                        val list = licensesState.data
                        if (list.isEmpty()) {
                            item {
                                Text(
                                    text = "No license keys created yet. Generate one above.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        } else {
                            items(list, key = { it.id }) { item ->
                                LicenseItemCard(
                                    license = item,
                                    onCopy = { clipboard.setText(AnnotatedString(item.id)) },
                                    onToggleStatus = { onToggleStatus(item) },
                                    onResetDevice = { onResetDevice(item) },
                                    onDelete = { onDeleteKey(item) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenseItemCard(
    license: LicenseKey,
    onCopy: () -> Unit,
    onToggleStatus: () -> Unit,
    onResetDevice: () -> Unit,
    onDelete: () -> Unit
) {
    val isActive = license.status == "active" && !license.checkExpired()
    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy", Locale.US) }
    val expiryLabel = license.expiresAt?.let { dateFormat.format(it.toDate()) } ?: "Lifetime"

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CarbonSurface),
        border = BorderStroke(1.dp, BorderHairline)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = "Key",
                        tint = if (isActive) ElectricCyan else CoralDead,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = license.id,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onCopy,
                    modifier = Modifier.testTag("copy_key_${license.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy key",
                        tint = ElectricCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${license.label} • Exp: $expiryLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    color = if (isActive) EmeraldContainer else CoralContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = when {
                            license.checkExpired() -> "EXPIRED"
                            license.status == "active" -> "ACTIVE"
                            else -> "DISABLED"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isActive) EmeraldLive else CoralDead,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Surface(
                color = if (license.boundDeviceId.isNotBlank()) CarbonElevated else AmberContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val devText = if (license.boundDeviceId.isNotBlank()) {
                    "Locked: ${license.boundDeviceName} (${license.boundEmail.ifBlank { license.boundDeviceId.take(10) }})"
                } else {
                    "Unbound • Ready for 1st device activation"
                }
                Text(
                    text = devText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (license.boundDeviceId.isNotBlank()) MaterialTheme.colorScheme.onSurface else AmberPulse,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onToggleStatus,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("toggle_key_${license.id}")
                ) {
                    Icon(
                        imageVector = if (license.status == "active") Icons.Rounded.Block else Icons.Rounded.CheckCircle,
                        contentDescription = "Toggle status",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (license.status == "active") "Disable" else "Enable",
                        style = MaterialTheme.typography.labelMedium
                    )
                }

                OutlinedButton(
                    onClick = onResetDevice,
                    enabled = license.boundDeviceId.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("reset_device_${license.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LockReset,
                        contentDescription = "Reset device lock",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset", style = MaterialTheme.typography.labelMedium)
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_key_${license.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Delete key",
                        tint = CoralDead
                    )
                }
            }
        }
    }
}
