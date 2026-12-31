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
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.SdAutoPullConfig
import com.example.ui.ActionFeedbackState
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val sdIntervalOptions = listOf(
    15L to "15m",
    30L to "30m",
    60L to "1h",
    120L to "2h",
    360L to "6h",
    720L to "12h",
    1440L to "24h"
)

private val LAST_RUN_FORMATTER = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SdAutoPullCard(
    config: SdAutoPullConfig,
    feedbackState: ActionFeedbackState,
    onUpdateConfig: ((SdAutoPullConfig) -> SdAutoPullConfig) -> Unit,
    onRunNow: () -> Unit,
    modifier: Modifier = Modifier,
    isAutoPullDownloading: Boolean = false,
    hasPausedAutoPull: Boolean = false,
    pausedAutoPullLabel: String = ""
) {
    val isRunning = feedbackState is ActionFeedbackState.Working || isAutoPullDownloading
    val intervalLabel = sdIntervalOptions.firstOrNull { it.first == config.intervalMinutes }?.second
        ?: "${config.intervalMinutes}m"

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Autorenew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Auto SD Card Pull",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                StatusPillBadge(
                    text = if (config.enabled) "ON • $intervalLabel" else "OFF",
                    containerColor = if (config.enabled) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (config.enabled) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    dotColor = if (config.enabled) MaterialTheme.colorScheme.secondary else null
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Regularly pulls newly recorded SD footage over local RTSP (0 MB Cloud quota). Tracks a watermark so clips aren't duplicated.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Enable Scheduled SD Pull", style = MaterialTheme.typography.labelLarge)
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { enabled ->
                        onUpdateConfig { it.copy(enabled = enabled) }
                    },
                    modifier = Modifier.testTag("sd_auto_pull_switch")
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text("Pull Frequency", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                sdIntervalOptions.forEach { (minutes, label) ->
                    FilterChip(
                        selected = config.intervalMinutes == minutes,
                        onClick = { onUpdateConfig { it.copy(intervalMinutes = minutes) } },
                        label = { Text(label) },
                        modifier = Modifier.testTag("sd_auto_interval_${minutes}m")
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Max Footage per Run", style = MaterialTheme.typography.labelLarge)
                Text(
                    text = "${config.segmentMinutes} min",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = config.segmentMinutes.toFloat(),
                onValueChange = { raw ->
                    val mins = raw.roundToInt().coerceIn(1, 10)
                    onUpdateConfig { it.copy(segmentMinutes = mins) }
                },
                valueRange = 1f..10f,
                steps = 8,
                modifier = Modifier.testTag("sd_auto_segment_slider")
            )
            Text(
                text = "SD playback pulls at 1× real-time speed; capped at 10 min per run to finish reliably within Android's background limit.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Safety Lag Behind Live", style = MaterialTheme.typography.labelLarge)
                Text(
                    text = "${config.delayLagMinutes} min",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = config.delayLagMinutes.toFloat(),
                onValueChange = { raw ->
                    val mins = raw.roundToInt().coerceIn(1, 15)
                    onUpdateConfig { it.copy(delayLagMinutes = mins) }
                },
                valueRange = 1f..15f,
                steps = 13,
                modifier = Modifier.testTag("sd_auto_lag_slider")
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Wi-Fi Only (Recommended)", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "Runs only on unmetered home Wi-Fi where the camera LAN is reachable.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.wifiOnly,
                    onCheckedChange = { wifiOnly ->
                        onUpdateConfig { it.copy(wifiOnly = wifiOnly) }
                    },
                    modifier = Modifier.testTag("sd_auto_wifi_switch")
                )
            }

            if (config.lastRunTimestampMs > 0L && config.lastRunSummary.isNotBlank()) {
                val timeStr = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(config.lastRunTimestampMs),
                    ZoneId.systemDefault()
                ).format(LAST_RUN_FORMATTER)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Last run ($timeStr): ${config.lastRunSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (config.lastRunSuccess) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onRunNow,
                enabled = !isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("sd_auto_run_now_button")
            ) {
                if (isRunning) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .size(18.dp)
                            .testTag("sd_auto_pull_loader")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Pulling Last ${config.segmentMinutes}m from SD...")
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (hasPausedAutoPull && pausedAutoPullLabel.isNotBlank()) {
                            "Resume Auto Pull ($pausedAutoPullLabel)"
                        } else if (hasPausedAutoPull) {
                            "Resume Auto Pull"
                        } else {
                            "Run Auto Pull Now (Last ${config.segmentMinutes}m)"
                        }
                    )
                }
            }

            if (feedbackState !is ActionFeedbackState.Idle) {
                Spacer(modifier = Modifier.height(10.dp))
                FeedbackBanner(
                    state = feedbackState,
                    modifier = Modifier.testTag("sd_auto_pull_feedback_banner")
                )
            }
        }
    }
}
