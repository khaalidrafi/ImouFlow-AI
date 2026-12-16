package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.guard.GuardWindowEvaluator
import com.example.model.AiTier
import com.example.model.GuardConfig
import com.example.model.GuardMonitorState
import com.example.model.GuardRuntimeStatus
import com.example.model.GuardWindowMode
import com.example.model.QuotaAndAiState
import com.example.ui.components.GuardCustomizationCard
import com.example.ui.components.StatusPillBadge
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiGuardScreen(
    guardConfig: GuardConfig,
    guardStatus: GuardRuntimeStatus,
    quotaState: QuotaAndAiState,
    onArmGuard: () -> Unit,
    onStopNow: () -> Unit,
    onSilenceAlarm: () -> Unit,
    onUpdateGuardConfig: ((GuardConfig) -> GuardConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val powerManager = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    var isBatteryExempt by remember {
        mutableStateOf(powerManager.isIgnoringBatteryOptimizations(context.packageName))
    }

    var hasNotifPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
        onArmGuard()
    }

    var editingStartTime by remember { mutableStateOf(false) }
    var editingEndTime by remember { mutableStateOf(false) }
    var editingUntilTime by remember { mutableStateOf(false) }
    var customCountdownText by remember { mutableStateOf(guardConfig.countdownMinutes.toString()) }

    LaunchedEffect(guardConfig.countdownMinutes) {
        customCountdownText = guardConfig.countdownMinutes.toString()
    }

    if (editingStartTime) {
        val state = rememberTimePickerState(
            initialHour = guardConfig.startMinuteOfDay / 60,
            initialMinute = guardConfig.startMinuteOfDay % 60,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { editingStartTime = false },
            title = { Text("Window Start (24h)") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    val min = state.hour * 60 + state.minute
                    onUpdateGuardConfig { it.copy(startMinuteOfDay = min) }
                    editingStartTime = false
                }) { Text("Set") }
            },
            dismissButton = {
                TextButton(onClick = { editingStartTime = false }) { Text("Cancel") }
            }
        )
    }

    if (editingEndTime) {
        val state = rememberTimePickerState(
            initialHour = guardConfig.endMinuteOfDay / 60,
            initialMinute = guardConfig.endMinuteOfDay % 60,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { editingEndTime = false },
            title = { Text("Window End (24h)") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    val min = state.hour * 60 + state.minute
                    onUpdateGuardConfig { it.copy(endMinuteOfDay = min) }
                    editingEndTime = false
                }) { Text("Set") }
            },
            dismissButton = {
                TextButton(onClick = { editingEndTime = false }) { Text("Cancel") }
            }
        )
    }

    if (editingUntilTime) {
        val state = rememberTimePickerState(
            initialHour = guardConfig.untilMinuteOfDay / 60,
            initialMinute = guardConfig.untilMinuteOfDay % 60,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { editingUntilTime = false },
            title = { Text("Monitor Until Time (24h)") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    val min = state.hour * 60 + state.minute
                    onUpdateGuardConfig { it.copy(untilMinuteOfDay = min) }
                    editingUntilTime = false
                }) { Text("Set") }
            },
            dismissButton = {
                TextButton(onClick = { editingUntilTime = false }) { Text("Cancel") }
            }
        )
    }

    val tierContainerColor = when (guardStatus.activeAiTier) {
        AiTier.GEMINI_CLOUD, AiTier.GEMINI_FALLBACK_CLOUD -> MaterialTheme.colorScheme.secondaryContainer
        AiTier.MLKIT_ON_DEVICE -> MaterialTheme.colorScheme.tertiaryContainer
        AiTier.MOTION_SKIPPED -> MaterialTheme.colorScheme.primaryContainer
        AiTier.STANDBY -> MaterialTheme.colorScheme.surfaceVariant
    }
    val tierContentColor = when (guardStatus.activeAiTier) {
        AiTier.GEMINI_CLOUD, AiTier.GEMINI_FALLBACK_CLOUD -> MaterialTheme.colorScheme.onSecondaryContainer
        AiTier.MLKIT_ON_DEVICE -> MaterialTheme.colorScheme.onTertiaryContainer
        AiTier.MOTION_SKIPPED -> MaterialTheme.colorScheme.onPrimaryContainer
        AiTier.STANDBY -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val windowEval = remember(guardConfig, guardStatus.windowStatusDetail) {
        GuardWindowEvaluator.evaluate(guardConfig)
    }

    val totalFramesEvaluatedToday = quotaState.aiCallsToday + quotaState.aiCallsSavedToday
    val savedPct = if (totalFramesEvaluatedToday > 0) {
        (quotaState.aiCallsSavedToday * 100f) / totalFramesEvaluatedToday.toFloat()
    } else {
        0f
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.5.dp,
                        color = when {
                            guardStatus.monitorState == GuardMonitorState.ALERT_TRIGGERED -> MaterialTheme.colorScheme.error
                            guardConfig.armed -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                        },
                        shape = MaterialTheme.shapes.large
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = if (guardConfig.armed) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Hybrid AI Guard", style = MaterialTheme.typography.headlineSmall)
                        }
                        StatusPillBadge(
                            text = if (guardConfig.armed) guardStatus.monitorState.label else "Disarmed",
                            containerColor = if (guardConfig.armed) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            contentColor = if (guardConfig.armed) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            dotColor = if (guardConfig.armed) MaterialTheme.colorScheme.secondary else null
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        StatusPillBadge(
                            text = guardStatus.activeAiTier.badgeLabel,
                            containerColor = tierContainerColor,
                            contentColor = tierContentColor,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Cloud: ${quotaState.aiCallsToday}/${guardConfig.maxCloudCallsPerDay}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = guardStatus.windowStatusDetail.ifBlank { windowEval.statusDetail },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = guardStatus.lastSummary,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "RTSP subtype=${guardConfig.guardRtspSubtype} (0 MB) • Frames: ${guardStatus.framesAnalyzedSession} • Static: ${guardStatus.framesSkippedStaticSession} • ML Kit: ${guardStatus.framesClearedLocalSession}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (!guardConfig.armed) {
                            Button(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPermission) {
                                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        onArmGuard()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("arm_ai_guard_button")
                            ) {
                                Icon(Icons.Default.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Arm AI Guard")
                            }
                        } else {
                            Button(
                                onClick = onStopNow,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("stop_ai_guard_button")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Stop Now")
                            }
                        }

                        if (guardStatus.isAlarmRinging) {
                            OutlinedButton(
                                onClick = onSilenceAlarm,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("silence_alarm_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.VolumeOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Silence")
                            }
                        }
                    }
                }
            }
        }

        // Cost Engineering Telemetry Card
        item {
            val budgetRatio = (quotaState.aiCallsToday.toFloat() / guardConfig.maxCloudCallsPerDay.coerceAtLeast(1))
                .coerceIn(0f, 1f)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Savings, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Cost Engineering Telemetry", style = MaterialTheme.typography.titleMedium)
                        }
                        StatusPillBadge(
                            text = String.format(Locale.US, "%.0f%% Saved", savedPct),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Daily Cloud AI Budget (${quotaState.aiCallsToday} / ${guardConfig.maxCloudCallsPerDay})",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = "${quotaState.aiCallsSavedToday} calls saved today",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { budgetRatio },
                        color = if (budgetRatio >= 0.85f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Skipped by Motion Gate: ${quotaState.motionSkippedToday} • Cleared by ML Kit ($0): ${quotaState.mlKitClearedToday} • Session Cloud: ${guardStatus.cloudCallsSession}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Time-Scoped Monitoring Window", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        GuardWindowMode.entries.forEach { mode ->
                            FilterChip(
                                selected = guardConfig.windowMode == mode,
                                onClick = { onUpdateGuardConfig { it.copy(windowMode = mode) } },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("guard_window_chip_${mode.name.lowercase()}")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    when (guardConfig.windowMode) {
                        GuardWindowMode.DAILY_WINDOW -> {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = { editingStartTime = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("guard_daily_start_button")
                                ) {
                                    Text("Start ${GuardWindowEvaluator.formatMinuteOfDay(guardConfig.startMinuteOfDay)}")
                                }
                                OutlinedButton(
                                    onClick = { editingEndTime = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("guard_daily_end_button")
                                ) {
                                    Text("End ${GuardWindowEvaluator.formatMinuteOfDay(guardConfig.endMinuteOfDay)}")
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Supports overnight cross-midnight schedules (e.g., 23:00 to 06:00). Service pauses streams outside window.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        GuardWindowMode.COUNTDOWN -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(15, 30, 60, 120, 240, 480).forEach { mins ->
                                    val label = if (mins < 60) "${mins}m" else "${mins / 60}h"
                                    FilterChip(
                                        selected = guardConfig.countdownMinutes == mins,
                                        onClick = { onUpdateGuardConfig { it.copy(countdownMinutes = mins) } },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("guard_countdown_${mins}m")
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customCountdownText,
                                    onValueChange = { customCountdownText = it.filter(Char::isDigit) },
                                    label = { Text("Custom minutes (1..1440)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("guard_custom_countdown_input")
                                )
                                OutlinedButton(
                                    onClick = {
                                        val mins = customCountdownText.toIntOrNull()?.coerceIn(1, 1440) ?: 60
                                        customCountdownText = mins.toString()
                                        onUpdateGuardConfig { it.copy(countdownMinutes = mins) }
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Set")
                                }
                            }
                        }
                        GuardWindowMode.UNTIL_CLOCK_TIME -> {
                            OutlinedButton(
                                onClick = { editingUntilTime = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("guard_until_time_button")
                            ) {
                                Text("Monitor Until ${GuardWindowEvaluator.formatMinuteOfDay(guardConfig.untilMinuteOfDay)}")
                            }
                        }
                        GuardWindowMode.CONTINUOUS_24_7 -> {
                            Text(
                                text = "Monitors continuously until Stop Now is tapped.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item {
            GuardCustomizationCard(
                guardConfig = guardConfig,
                onUpdateGuardConfig = onUpdateGuardConfig
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Foreground Service Reliability", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            runCatching { context.startActivity(intent) }
                            isBatteryExempt = powerManager.isIgnoringBatteryOptimizations(context.packageName)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("battery_optimization_button")
                    ) {
                        Icon(Icons.Default.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (isBatteryExempt) {
                                "Battery Optimization Exempted"
                            } else {
                                "Exempt App from Battery Optimization"
                            }
                        )
                    }

                    if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("request_notification_permission_button")
                        ) {
                            Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Enable Intruder Alert Notifications")
                        }
                    }
                }
            }
        }
    }
}
