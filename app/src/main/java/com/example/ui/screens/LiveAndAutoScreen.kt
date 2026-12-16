package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.ClipHistoryEntity
import com.example.model.CameraSettings
import com.example.model.QuotaAndAiState
import com.example.model.RoutingMode
import com.example.ui.ActionFeedbackState
import com.example.ui.LivePreviewState
import com.example.ui.components.ClipHistoryRowCard
import com.example.ui.components.FeedbackBanner
import com.example.ui.components.LiveStreamPlayerBox
import com.example.ui.components.QuotaProgressCard
import com.example.ui.components.StatusPillBadge
import com.example.ui.components.VideoPlayerDialog
import kotlin.math.roundToInt

private val schedulePresets = listOf(
    0L to "Off",
    15L to "15m",
    30L to "30m",
    60L to "1h",
    120L to "2h",
    360L to "6h",
    720L to "12h"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveAndAutoScreen(
    cameraSettings: CameraSettings,
    quotaState: QuotaAndAiState,
    captureFeedback: ActionFeedbackState,
    photosFeedback: ActionFeedbackState,
    livePreviewState: LivePreviewState,
    clipHistory: List<ClipHistoryEntity>,
    onCaptureNow: () -> Unit,
    onDurationChanged: (Int) -> Unit,
    onRoutingChanged: (RoutingMode) -> Unit,
    onScheduleChanged: (intervalMinutes: Long, wifiOnly: Boolean) -> Unit,
    onStartPreview: () -> Unit,
    onStopPreview: () -> Unit,
    onUploadClipPhotos: (clipId: Long, deleteLocalAfter: Boolean) -> Unit,
    onDeleteLocalClip: (Long) -> Unit,
    onDeleteClip: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var playingClip by remember { mutableStateOf<ClipHistoryEntity?>(null) }
    var customMinutesText by remember {
        mutableStateOf(
            if (cameraSettings.scheduleIntervalMinutes > 0L) {
                cameraSettings.scheduleIntervalMinutes.toString()
            } else {
                ""
            }
        )
    }

    LaunchedEffect(cameraSettings.scheduleIntervalMinutes) {
        if (cameraSettings.scheduleIntervalMinutes > 0L) {
            customMinutesText = cameraSettings.scheduleIntervalMinutes.toString()
        }
    }

    playingClip?.let { clip ->
        VideoPlayerDialog(
            uriString = clip.mediaStoreUri,
            title = clip.filename,
            onDismiss = { playingClip = null }
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Card(
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), MaterialTheme.shapes.large)
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Image(
                        painter = painterResource(id = R.drawable.img_camera_hero),
                        contentDescription = "Imou IPC-A22EP-L monitoring illustration",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(172.dp)
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.35f),
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
                                    )
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            StatusPillBadge(
                                text = "IPC-A22EP-L • ${cameraSettings.routingMode.label}",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                dotColor = MaterialTheme.colorScheme.secondary
                            )
                            StatusPillBadge(
                                text = "DCIM/${cameraSettings.dcimSubfolder}",
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Live Capture & Auto-Sync",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Saves ${cameraSettings.clipDurationSec}s MP4 clips to DCIM/${cameraSettings.dcimSubfolder} with optional Google Photos API upload & local cleanup.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = onCaptureNow,
                                enabled = captureFeedback !is ActionFeedbackState.Working,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("capture_now_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Capture Now (${cameraSettings.clipDurationSec}s)")
                            }
                            OutlinedButton(
                                onClick = {
                                    if (livePreviewState is LivePreviewState.Active) {
                                        onStopPreview()
                                    } else {
                                        onStartPreview()
                                    }
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("toggle_live_preview_button")
                            ) {
                                Icon(
                                    imageVector = if (livePreviewState is LivePreviewState.Active) {
                                        Icons.Default.Stop
                                    } else {
                                        Icons.Default.LiveTv
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (livePreviewState is LivePreviewState.Active) "Close" else "Preview")
                            }
                        }
                    }
                }
            }
        }

        item {
            FeedbackBanner(state = captureFeedback)
        }

        if (photosFeedback !is ActionFeedbackState.Idle) {
            item {
                FeedbackBanner(state = photosFeedback)
            }
        }

        if (livePreviewState !is LivePreviewState.Inactive) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        when (livePreviewState) {
                            LivePreviewState.Inactive -> Unit
                            LivePreviewState.Connecting -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text("Connecting to live stream...", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            is LivePreviewState.Active -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Live Stream Preview", style = MaterialTheme.typography.titleMedium)
                                    StatusPillBadge(
                                        text = livePreviewState.label,
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        dotColor = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                LiveStreamPlayerBox(
                                    streamUrl = livePreviewState.streamUrl,
                                    isRtsp = livePreviewState.isRtsp,
                                    forceRtpTcp = cameraSettings.forceRtpTcp,
                                    rtspTimeoutSec = cameraSettings.rtspTimeoutSec
                                )
                            }
                            is LivePreviewState.Error -> {
                                Text(
                                    text = livePreviewState.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            QuotaProgressCard(
                usedMb = quotaState.cloudMbUsed,
                limitMb = quotaState.cloudMonthlyLimitMb,
                monthKey = quotaState.monthKey
            )
        }

        // Routing, Clip Duration & WorkManager Schedule Controls
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Routing & Auto-Download Schedule", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Connection Mode",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RoutingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = cameraSettings.routingMode == mode,
                                onClick = { onRoutingChanged(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("routing_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        text = cameraSettings.routingMode.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Clip Duration",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${cameraSettings.clipDurationSec}s",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = cameraSettings.clipDurationSec.toFloat(),
                        onValueChange = { onDurationChanged(((it / 5f).roundToInt() * 5).coerceIn(5, 120)) },
                        valueRange = 5f..120f,
                        steps = 22,
                        modifier = Modifier.testTag("clip_duration_slider")
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Periodic Auto-Download (WorkManager)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        schedulePresets.forEach { (mins, label) ->
                            FilterChip(
                                selected = cameraSettings.scheduleIntervalMinutes == mins,
                                onClick = { onScheduleChanged(mins, cameraSettings.scheduleWifiOnly) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("schedule_chip_${mins}m")
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = customMinutesText,
                            onValueChange = { customMinutesText = it.filter(Char::isDigit) },
                            label = { Text("Custom min (>=15)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("custom_schedule_minutes_input")
                        )
                        OutlinedButton(
                            onClick = {
                                val parsed = customMinutesText.toLongOrNull()?.coerceAtLeast(15L) ?: 15L
                                customMinutesText = parsed.toString()
                                onScheduleChanged(parsed, cameraSettings.scheduleWifiOnly)
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("apply_custom_schedule_button")
                        ) {
                            Text("Apply")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Run Scheduled Sync on Wi-Fi Only", style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "Requires unmetered Wi-Fi network before auto-capture.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = cameraSettings.scheduleWifiOnly,
                            onCheckedChange = { wifiOnly ->
                                onScheduleChanged(cameraSettings.scheduleIntervalMinutes, wifiOnly)
                            },
                            modifier = Modifier.testTag("schedule_wifi_only_switch")
                        )
                    }
                }
            }
        }

        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.VideoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Saved Clips History", style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    text = "${clipHistory.size} clips",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (clipHistory.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VideoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No clips captured yet",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Configure your IPC-A22EP-L in Settings and tap Capture Now to export MP4s to DCIM/${cameraSettings.dcimSubfolder}.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(clipHistory, key = { it.id }) { clip ->
                ClipHistoryRowCard(
                    clip = clip,
                    onPlay = { playingClip = clip },
                    onShare = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, Uri.parse(clip.mediaStoreUri))
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share ${clip.filename}"))
                    },
                    onUploadPhotos = { deleteAfter ->
                        onUploadClipPhotos(clip.id, deleteAfter)
                    },
                    onOpenInPhotos = {
                        if (clip.photosProductUrl.isNotBlank()) {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(clip.photosProductUrl))
                                )
                            }
                        }
                    },
                    onDeleteLocalFile = { onDeleteLocalClip(clip.id) },
                    onRemoveFromHistory = { onDeleteClip(clip.id) }
                )
            }
        }
    }
}
