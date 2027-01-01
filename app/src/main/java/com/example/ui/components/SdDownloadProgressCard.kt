package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.SdDownloadPlanner
import com.example.model.SdDownloadStatus
import com.example.model.SdDownloadUiState

@Composable
fun SdDownloadProgressCard(
    state: SdDownloadUiState,
    onPause: () -> Unit,
    onForceStop: () -> Unit,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    onDismissCompleted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val job = state.job ?: return
    val isDownloading = job.status == SdDownloadStatus.DOWNLOADING
    val isPaused = job.status == SdDownloadStatus.PAUSED
    val isCompleted = job.status == SdDownloadStatus.COMPLETED
    val isError = job.status == SdDownloadStatus.ERROR

    val totalBytesSoFar = if (isCompleted) {
        job.completedBytes
    } else {
        job.completedBytes + state.activeChunkBytes
    }
    val elapsedSec = if (isCompleted) {
        job.totalDurationSec
    } else {
        (job.completedDurationSec + state.activeChunkElapsedSec).coerceAtMost(job.totalDurationSec)
    }

    val animatedProgress by animateFloatAsState(
        targetValue = (state.progressPercent.coerceIn(0, 100) / 100f),
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 220f),
        label = "sd_download_progress"
    )

    val borderColor = when (job.status) {
        SdDownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
        SdDownloadStatus.PAUSED -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.65f)
        SdDownloadStatus.COMPLETED -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
        SdDownloadStatus.ERROR -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
        SdDownloadStatus.IDLE -> MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
    }

    val headerGradient = when (job.status) {
        SdDownloadStatus.DOWNLOADING -> Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                MaterialTheme.colorScheme.surface
            )
        )
        SdDownloadStatus.PAUSED -> Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                MaterialTheme.colorScheme.surface
            )
        )
        SdDownloadStatus.COMPLETED -> Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                MaterialTheme.colorScheme.surface
            )
        )
        SdDownloadStatus.ERROR -> Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                MaterialTheme.colorScheme.surface
            )
        )
        SdDownloadStatus.IDLE -> Brush.horizontalGradient(
            listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surface)
        )
    }

    val (pillText, pillBg, pillFg, pillDot) = when (job.status) {
        SdDownloadStatus.DOWNLOADING -> Quad(
            "DOWNLOADING",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            MaterialTheme.colorScheme.primary
        )
        SdDownloadStatus.PAUSED -> Quad(
            "PAUSED",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
            MaterialTheme.colorScheme.tertiary
        )
        SdDownloadStatus.COMPLETED -> Quad(
            "SAVED",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            MaterialTheme.colorScheme.secondary
        )
        SdDownloadStatus.ERROR -> Quad(
            "INTERRUPTED",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            MaterialTheme.colorScheme.error
        )
        SdDownloadStatus.IDLE -> Quad(
            "IDLE",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            null
        )
    }

    AnimatedVisibility(visible = job.status != SdDownloadStatus.IDLE) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = MaterialTheme.shapes.medium,
            modifier = modifier
                .fillMaxWidth()
                .border(1.2.dp, borderColor, MaterialTheme.shapes.medium)
                .testTag("sd_download_progress_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerGradient)
                    .padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        val headerIcon = when {
                            isCompleted -> Icons.Default.CheckCircle
                            isError -> Icons.Default.ErrorOutline
                            isPaused -> Icons.Default.Pause
                            else -> Icons.Default.SdStorage
                        }
                        val iconTint = when {
                            isCompleted -> MaterialTheme.colorScheme.secondary
                            isError -> MaterialTheme.colorScheme.error
                            isPaused -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.primary
                        }
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = pillText,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPillBadge(
                            text = pillText,
                            containerColor = pillBg,
                            contentColor = pillFg,
                            dotColor = pillDot
                        )
                    }

                    Text(
                        text = "${state.progressPercent.coerceIn(0, 100)}%",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("sd_download_percent_text")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Progress bar: indeterminate only during initial RTSP handshake before frames/bytes flow
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                ) {
                    if (isDownloading && state.isIndeterminate && totalBytesSoFar == 0L && elapsedSec == 0) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .testTag("sd_download_progress_bar_indeterminate"),
                            strokeCap = StrokeCap.Round,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .testTag("sd_download_progress_bar"),
                            color = when {
                                isCompleted -> MaterialTheme.colorScheme.secondary
                                isError -> MaterialTheme.colorScheme.error
                                isPaused -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.primary
                            },
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            strokeCap = StrokeCap.Round
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Size & time report row
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val sizeText = SdDownloadPlanner.formatSizeReport(
                        downloadedBytes = totalBytesSoFar,
                        estimatedTotalBytes = job.estimatedTotalBytes,
                        bytesPerSec = if (isDownloading) state.bytesPerSec else 0L,
                        isCompleted = isCompleted
                    )
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sd_download_size_text")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${SdDownloadPlanner.formatDuration(elapsedSec)} / ${SdDownloadPlanner.formatDuration(job.totalDurationSec)}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("sd_download_time_text")
                    )
                }

                val liveStage = state.stageMessage.ifBlank { job.stageMessage }
                if (liveStage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            append(liveStage)
                            if (isDownloading && totalBytesSoFar == 0L && state.networkBytesReceived > 0L) {
                                append(" (${SdDownloadPlanner.formatSize(state.networkBytesReceived)} received)")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isError && job.errorMessage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = job.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (job.completedChunkPaths.isNotEmpty() && !isCompleted) {
                    val resumeAt = SdDownloadPlanner.formatRtspTimeParam(
                        job.startEpochMs + job.completedDurationSec * 1000L
                    ).substringAfterLast("_").let {
                        val stamp = SdDownloadPlanner.formatRtspTimeParam(job.startEpochMs + job.completedDurationSec * 1000L)
                        if (stamp.length >= 19) stamp.substring(11).replace("_", ":") else it
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${job.completedChunkPaths.size} part${if (job.completedChunkPaths.size == 1) "" else "s"} saved • resumes from $resumeAt",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (isCompleted && state.savedFilename.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = buildString {
                            append("Saved ${state.savedFilename} to DCIM/${job.dcimSubfolder}")
                            if (state.photosUploaded) append(" • Synced to Google Photos")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Action controls with 48.dp minimum touch targets
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    when {
                        isDownloading -> {
                            FilledTonalButton(
                                onClick = if (state.isPausing) onForceStop else onPause,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag(if (state.isPausing) "sd_download_force_stop_button" else "sd_download_pause_button")
                            ) {
                                Icon(
                                    imageVector = if (state.isPausing) Icons.Default.Close else Icons.Default.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (state.isPausing) "Stop Now" else "Pause")
                            }
                            IconButton(
                                onClick = onDiscard,
                                modifier = Modifier.testTag("sd_download_discard_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Cancel and discard download",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        isPaused || isError -> {
                            Button(
                                onClick = onResume,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("sd_download_resume_button")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    when {
                                        job.completedDurationSec > 0 ->
                                            "Resume from ${SdDownloadPlanner.formatDuration(job.completedDurationSec)}"
                                        isPaused -> "Resume Download"
                                        else -> "Retry Download"
                                    }
                                )
                            }
                            OutlinedButton(
                                onClick = onDiscard,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("sd_download_discard_button")
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Discard")
                            }
                        }
                        isCompleted -> {
                            OutlinedButton(
                                onClick = onDismissCompleted,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("sd_download_dismiss_button")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
