package com.example.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.AiCostMode
import com.example.model.GuardConfig
import java.util.Locale
import kotlin.math.roundToInt

private val geminiModelOptions = listOf(
    "gemini-3.5-flash-lite" to "3.5 Flash-Lite (Cheapest)",
    "gemini-4-hydrogen" to "4 Hydrogen",
    "gemini-3.8-flash" to "3.8 Flash"
)

private val imageSizeOptions = listOf(384, 512, 768)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuardCustomizationCard(
    guardConfig: GuardConfig,
    onUpdateGuardConfig: ((GuardConfig) -> GuardConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    var promptDraft by remember { mutableStateOf(guardConfig.customAiPrompt) }
    LaunchedEffect(guardConfig.customAiPrompt) {
        promptDraft = guardConfig.customAiPrompt
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("AI Cost Engineering & Alert Rules", style = MaterialTheme.typography.titleMedium)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Cost & Inference Strategy", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AiCostMode.entries.forEach { mode ->
                    FilterChip(
                        selected = guardConfig.aiCostMode == mode,
                        onClick = { onUpdateGuardConfig { it.copy(aiCostMode = mode) } },
                        label = { Text(mode.label) },
                        modifier = Modifier.testTag("ai_cost_mode_${mode.name.lowercase()}")
                    )
                }
            }
            Text(
                text = guardConfig.aiCostMode.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))
            SwitchSettingRow(
                title = "Pixel Motion Diff Gate ($0)",
                subtitle = "Skips both ML Kit & Cloud Gemini when frame delta stays below threshold.",
                checked = guardConfig.motionGateEnabled,
                onCheckedChange = { checked -> onUpdateGuardConfig { it.copy(motionGateEnabled = checked) } },
                testTag = "motion_gate_switch"
            )

            if (guardConfig.motionGateEnabled) {
                LabeledSlider(
                    label = "Motion Sensitivity Threshold",
                    valueText = String.format(Locale.US, "%.1f%% px", guardConfig.motionThresholdPct),
                    value = guardConfig.motionThresholdPct,
                    range = 0.5f..15.0f,
                    steps = 28,
                    testTag = "motion_threshold_slider",
                    onValueChange = { raw ->
                        val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0.5f, 15.0f)
                        onUpdateGuardConfig { it.copy(motionThresholdPct = snapped) }
                    }
                )
                LabeledSlider(
                    label = "Static Scene Heartbeat Scan",
                    valueText = if (guardConfig.staticHeartbeatSec == 0) "Off" else "${guardConfig.staticHeartbeatSec}s",
                    value = guardConfig.staticHeartbeatSec.toFloat(),
                    range = 0f..300f,
                    steps = 9,
                    testTag = "static_heartbeat_slider",
                    onValueChange = { raw ->
                        val sec = ((raw / 30f).roundToInt() * 30).coerceIn(0, 300)
                        onUpdateGuardConfig { it.copy(staticHeartbeatSec = sec) }
                    }
                )
            }

            if (guardConfig.aiCostMode != AiCostMode.ON_DEVICE_ONLY) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text("Cloud Gemini Budget & Payload", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    geminiModelOptions.forEach { (modelId, label) ->
                        FilterChip(
                            selected = guardConfig.primaryCloudModel == modelId,
                            onClick = { onUpdateGuardConfig { it.copy(primaryCloudModel = modelId) } },
                            label = { Text(label) },
                            modifier = Modifier.testTag("guard_model_$modelId")
                        )
                    }
                }

                LabeledSlider(
                    label = "Daily Cloud AI Call Budget",
                    valueText = "${guardConfig.maxCloudCallsPerDay}/day",
                    value = guardConfig.maxCloudCallsPerDay.toFloat(),
                    range = 10f..500f,
                    steps = 48,
                    testTag = "max_cloud_calls_slider",
                    onValueChange = { raw ->
                        val cap = ((raw / 10f).roundToInt() * 10).coerceIn(10, 500)
                        onUpdateGuardConfig { it.copy(maxCloudCallsPerDay = cap) }
                    }
                )

                LabeledSlider(
                    label = "Min Cloud Verify Cooldown",
                    valueText = "${guardConfig.minCloudVerifyIntervalSec}s",
                    value = guardConfig.minCloudVerifyIntervalSec.toFloat(),
                    range = 0f..120f,
                    steps = 11,
                    testTag = "min_cloud_interval_slider",
                    onValueChange = { raw ->
                        val sec = ((raw / 10f).roundToInt() * 10).coerceIn(0, 120)
                        onUpdateGuardConfig { it.copy(minCloudVerifyIntervalSec = sec) }
                    }
                )

                Text("Cloud Vision Payload Max Dimension", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    imageSizeOptions.forEach { px ->
                        FilterChip(
                            selected = guardConfig.cloudImageMaxDimPx == px,
                            onClick = { onUpdateGuardConfig { it.copy(cloudImageMaxDimPx = px) } },
                            label = { Text("${px}px") },
                            modifier = Modifier.testTag("cloud_img_dim_${px}")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = promptDraft,
                    onValueChange = {
                        promptDraft = it
                        onUpdateGuardConfig { cfg -> cfg.copy(customAiPrompt = it) }
                    },
                    label = { Text("Custom Security AI Prompt") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("guard_custom_prompt_input")
                )

                LabeledSlider(
                    label = "Rate-Limit (429) Cooldown",
                    valueText = "${guardConfig.tier1CooldownMinutes}m",
                    value = guardConfig.tier1CooldownMinutes.toFloat(),
                    range = 1f..60f,
                    steps = 11,
                    testTag = "tier1_cooldown_slider",
                    onValueChange = { raw ->
                        val snapped = raw.roundToInt().coerceIn(1, 60)
                        onUpdateGuardConfig { it.copy(tier1CooldownMinutes = snapped) }
                    }
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text("Guard RTSP Stream Quality", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = guardConfig.guardRtspSubtype == 1,
                    onClick = { onUpdateGuardConfig { it.copy(guardRtspSubtype = 1) } },
                    label = { Text("1 • SD Sub (Fast)") },
                    modifier = Modifier.testTag("guard_subtype_sd_chip")
                )
                FilterChip(
                    selected = guardConfig.guardRtspSubtype == 0,
                    onClick = { onUpdateGuardConfig { it.copy(guardRtspSubtype = 0) } },
                    label = { Text("0 • HD Main") },
                    modifier = Modifier.testTag("guard_subtype_hd_chip")
                )
            }

            LabeledSlider(
                label = "Frame Sample Interval",
                valueText = String.format(Locale.US, "%.1fs", guardConfig.sampleIntervalMs / 1000.0),
                value = guardConfig.sampleIntervalMs.toFloat(),
                range = 1000f..10_000f,
                steps = 17,
                testTag = "sample_interval_slider",
                onValueChange = { raw ->
                    val snapped = ((raw / 500f).roundToInt() * 500L).coerceIn(1000L, 10_000L)
                    onUpdateGuardConfig { it.copy(sampleIntervalMs = snapped) }
                }
            )

            LabeledSlider(
                label = "Alert Cooldown",
                valueText = "${guardConfig.cooldownSec}s",
                value = guardConfig.cooldownSec.toFloat(),
                range = 15f..300f,
                steps = 18,
                testTag = "alert_cooldown_slider",
                onValueChange = { raw ->
                    val snapped = ((raw / 15f).roundToInt() * 15).coerceIn(15, 300)
                    onUpdateGuardConfig { it.copy(cooldownSec = snapped) }
                }
            )

            LabeledSlider(
                label = "ML Kit Pose Confidence",
                valueText = String.format(Locale.US, "%.2f", guardConfig.mlKitConfidenceThreshold),
                value = guardConfig.mlKitConfidenceThreshold,
                range = 0.40f..0.90f,
                steps = 9,
                testTag = "mlkit_confidence_slider",
                onValueChange = { raw ->
                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.40f, 0.90f)
                    onUpdateGuardConfig { it.copy(mlKitConfidenceThreshold = snapped) }
                }
            )

            LabeledSlider(
                label = "ML Kit Min Visible Landmarks",
                valueText = "${guardConfig.mlKitMinLandmarks}",
                value = guardConfig.mlKitMinLandmarks.toFloat(),
                range = 1f..6f,
                steps = 4,
                testTag = "mlkit_landmarks_slider",
                onValueChange = { raw ->
                    onUpdateGuardConfig { it.copy(mlKitMinLandmarks = raw.roundToInt().coerceIn(1, 6)) }
                }
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SwitchSettingRow(
                title = "Sound Loud Alarm (USAGE_ALARM)",
                subtitle = "Plays siren + raises high-priority alert notification.",
                checked = guardConfig.alarmEnabled,
                onCheckedChange = { checked -> onUpdateGuardConfig { it.copy(alarmEnabled = checked) } },
                testTag = "alarm_enabled_switch"
            )

            if (guardConfig.alarmEnabled) {
                LabeledSlider(
                    label = "Alarm Siren Duration",
                    valueText = "${guardConfig.alarmDurationSec}s",
                    value = guardConfig.alarmDurationSec.toFloat(),
                    range = 3f..30f,
                    steps = 8,
                    testTag = "alarm_duration_slider",
                    onValueChange = { raw ->
                        onUpdateGuardConfig { it.copy(alarmDurationSec = raw.roundToInt().coerceIn(3, 30)) }
                    }
                )
                LabeledSlider(
                    label = "Alarm Volume",
                    valueText = "${guardConfig.alarmVolumePercent}%",
                    value = guardConfig.alarmVolumePercent.toFloat(),
                    range = 10f..100f,
                    steps = 8,
                    testTag = "alarm_volume_slider",
                    onValueChange = { raw ->
                        val pct = ((raw / 10f).roundToInt() * 10).coerceIn(10, 100)
                        onUpdateGuardConfig { it.copy(alarmVolumePercent = pct) }
                    }
                )
            }

            SwitchSettingRow(
                title = "Haptic Vibration on Alert",
                subtitle = "Triggers repeating vibration pattern during alarm.",
                checked = guardConfig.vibrateEnabled,
                onCheckedChange = { checked -> onUpdateGuardConfig { it.copy(vibrateEnabled = checked) } },
                testTag = "vibrate_enabled_switch"
            )

            SwitchSettingRow(
                title = "Auto-Record Intruder Evidence Clip",
                subtitle = "Saves ${guardConfig.evidenceDurationSec}s MP4 on threat detection.",
                checked = guardConfig.autoRecordEvidence,
                onCheckedChange = { checked -> onUpdateGuardConfig { it.copy(autoRecordEvidence = checked) } },
                testTag = "auto_record_evidence_switch"
            )

            if (guardConfig.autoRecordEvidence) {
                LabeledSlider(
                    label = "Evidence Clip Duration",
                    valueText = "${guardConfig.evidenceDurationSec}s",
                    value = guardConfig.evidenceDurationSec.toFloat(),
                    range = 5f..30f,
                    steps = 4,
                    testTag = "evidence_duration_slider",
                    onValueChange = { raw ->
                        val sec = ((raw / 5f).roundToInt() * 5).coerceIn(5, 30)
                        onUpdateGuardConfig { it.copy(evidenceDurationSec = sec) }
                    }
                )
            }

            LabeledSlider(
                label = "Max RTSP Reconnect Backoff",
                valueText = "${guardConfig.maxReconnectBackoffSec}s",
                value = guardConfig.maxReconnectBackoffSec.toFloat(),
                range = 10f..120f,
                steps = 10,
                testTag = "reconnect_backoff_slider",
                onValueChange = { raw ->
                    val sec = ((raw / 10f).roundToInt() * 10).coerceIn(10, 120)
                    onUpdateGuardConfig { it.copy(maxReconnectBackoffSec = sec) }
                }
            )
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            modifier = Modifier.testTag(testTag)
        )
    }
}
