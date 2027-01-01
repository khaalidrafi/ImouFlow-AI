package com.example.ui.screens

import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.SdAutoPullConfig
import com.example.model.SdDownloadPlanner
import com.example.model.SdDownloadStatus
import com.example.model.SdDownloadUiState
import com.example.model.SdRecordSegment
import com.example.ui.ActionFeedbackState
import com.example.ui.SdQueryState
import com.example.ui.components.FeedbackBanner
import com.example.ui.components.SdAutoPullCard
import com.example.ui.components.SdDownloadProgressCard
import com.example.ui.components.StatusPillBadge
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SdCardScreen(
    sdQueryState: SdQueryState,
    sdDownloadUiState: SdDownloadUiState,
    sdAutoPullConfig: SdAutoPullConfig,
    sdAutoPullFeedback: ActionFeedbackState,
    onDownloadSegment: (LocalDate, Int, Int, Int, Int) -> Unit,
    onPauseDownload: () -> Unit,
    onForceStopDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onDiscardDownload: () -> Unit,
    onDismissCompletedDownload: () -> Unit,
    onQueryCloudRecords: (LocalDate, Int, Int, Int, Int) -> Unit,
    onUpdateSdAutoPullConfig: ((SdAutoPullConfig) -> SdAutoPullConfig) -> Unit,
    onRunSdAutoPullNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val defaultStart = remember { LocalDateTime.now().minusMinutes(4) }
    val defaultEnd = remember { defaultStart.plusMinutes(2) }
    var selectedDate by remember { mutableStateOf(defaultStart.toLocalDate()) }
    var startHour by remember { mutableIntStateOf(defaultStart.hour) }
    var startMinute by remember { mutableIntStateOf(defaultStart.minute) }
    var endHour by remember { mutableIntStateOf(defaultEnd.hour) }
    var endMinute by remember { mutableIntStateOf(defaultEnd.minute) }
    val activeJob = sdDownloadUiState.job
    val isDownloading = activeJob?.status == SdDownloadStatus.DOWNLOADING
    val hasSavedPartialJob = activeJob != null &&
        activeJob.status != SdDownloadStatus.COMPLETED &&
        activeJob.status != SdDownloadStatus.IDLE &&
        activeJob.completedDurationSec > 0
    val isAutoPullDownloading = isDownloading && activeJob?.isAutoPull == true
    val hasPausedAutoPull = hasSavedPartialJob && activeJob?.isAutoPull == true
    val pausedAutoPullLabel = if (hasPausedAutoPull && activeJob != null) {
        SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)
    } else {
        ""
    }

    var showDatePicker by remember { mutableStateOf(false) }
    var showStartTimePicker by remember { mutableStateOf(false) }
    var showEndTimePicker by remember { mutableStateOf(false) }
    var showReplaceDialog by remember { mutableStateOf(false) }

    if (showDatePicker) {
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    dateState.selectedDateMillis?.let { millis ->
                        selectedDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    showDatePicker = false
                }) {
                    Text("Select")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = dateState)
        }
    }

    if (showStartTimePicker) {
        val timeState = rememberTimePickerState(initialHour = startHour, initialMinute = startMinute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { showStartTimePicker = false },
            title = { Text("Start Time (24h)") },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    startHour = timeState.hour
                    startMinute = timeState.minute
                    showStartTimePicker = false
                }) { Text("Set") }
            },
            dismissButton = {
                TextButton(onClick = { showStartTimePicker = false }) { Text("Cancel") }
            }
        )
    }

    if (showEndTimePicker) {
        val timeState = rememberTimePickerState(initialHour = endHour, initialMinute = endMinute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { showEndTimePicker = false },
            title = { Text("End Time (24h)") },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    endHour = timeState.hour
                    endMinute = timeState.minute
                    showEndTimePicker = false
                }) { Text("Set") }
            },
            dismissButton = {
                TextButton(onClick = { showEndTimePicker = false }) { Text("Cancel") }
            }
        )
    }

    val startParam = String.format(
        Locale.US,
        "%s_%02d_%02d_00",
        selectedDate.format(DateTimeFormatter.ofPattern("yyyy_MM_dd")),
        startHour,
        startMinute
    )
    val endParam = String.format(
        Locale.US,
        "%s_%02d_%02d_00",
        selectedDate.format(DateTimeFormatter.ofPattern("yyyy_MM_dd")),
        endHour,
        endMinute
    )
    val selectedRangeSec = remember(selectedDate, startHour, startMinute, endHour, endMinute) {
        val s = LocalDateTime.of(selectedDate, LocalTime.of(startHour, startMinute, 0))
        var e = LocalDateTime.of(selectedDate, LocalTime.of(endHour, endMinute, 0))
        if (!e.isAfter(s)) e = e.plusDays(1)
        Duration.between(s, e).seconds.toInt().coerceAtLeast(5)
    }
    val selectedEndParam = remember(selectedDate, startHour, startMinute, endHour, endMinute) {
        val s = LocalDateTime.of(selectedDate, LocalTime.of(startHour, startMinute, 0))
        var e = LocalDateTime.of(selectedDate, LocalTime.of(endHour, endMinute, 0))
        if (!e.isAfter(s)) e = e.plusDays(1)
        e.format(DateTimeFormatter.ofPattern("yyyy_MM_dd_HH_mm_ss", Locale.US))
    }
    val selectedJobId = SdDownloadPlanner.buildJobId(startParam, selectedEndParam)
    val matchesSavedPartialJob = hasSavedPartialJob && activeJob?.jobId == selectedJobId

    if (showReplaceDialog && activeJob != null) {
        AlertDialog(
            onDismissRequest = { showReplaceDialog = false },
            title = { Text("Replace Paused Download?") },
            text = {
                Text(
                    "You have ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} saved from an earlier SD pull. " +
                        "Starting a new range will discard that saved progress."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showReplaceDialog = false
                    onDownloadSegment(selectedDate, startHour, startMinute, endHour, endMinute)
                }) {
                    Text("Replace & Start New")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showReplaceDialog = false
                        onResumeDownload()
                    }) {
                        Text("Resume Saved")
                    }
                    TextButton(onClick = { showReplaceDialog = false }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.SdStorage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text("SD Card Playback & Records", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "Pull local SD segments via RTSP TCP or inspect Cloud records",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Scheduled Auto SD Card Pull Card
        item {
            SdAutoPullCard(
                config = sdAutoPullConfig,
                feedbackState = sdAutoPullFeedback,
                onUpdateConfig = onUpdateSdAutoPullConfig,
                onRunNow = onRunSdAutoPullNow,
                isAutoPullDownloading = isAutoPullDownloading,
                hasPausedAutoPull = hasPausedAutoPull,
                pausedAutoPullLabel = pausedAutoPullLabel
            )
        }

        // Date & Time Range Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Local RTSP Playback Range", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = { showDatePicker = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("sd_date_picker_button")
                    ) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Date: $selectedDate")
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = { showStartTimePicker = true },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("sd_start_time_button")
                        ) {
                            Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(String.format(Locale.US, "Start %02d:%02d", startHour, startMinute))
                        }
                        OutlinedButton(
                            onClick = { showEndTimePicker = true },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("sd_end_time_button")
                        ) {
                            Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(String.format(Locale.US, "End %02d:%02d", endHour, endMinute))
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "/cam/playback?starttime=$startParam&endtime=$endParam",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Selected duration: ${SdDownloadPlanner.formatDuration(selectedRangeSec)} (RTSP playback pulls at ~1× real time; pauses cleanly if you leave the app).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = {
                                when {
                                    matchesSavedPartialJob -> onResumeDownload()
                                    hasSavedPartialJob -> showReplaceDialog = true
                                    else -> onDownloadSegment(selectedDate, startHour, startMinute, endHour, endMinute)
                                }
                            },
                            enabled = !isDownloading,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("sd_download_rtsp_button")
                        ) {
                            Icon(
                                imageVector = if (matchesSavedPartialJob) Icons.Default.PlayArrow else Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                when {
                                    isDownloading -> "Pulling..."
                                    matchesSavedPartialJob -> "Resume Download"
                                    else -> "Pull via RTSP"
                                }
                            )
                        }

                        OutlinedButton(
                            onClick = { onQueryCloudRecords(selectedDate, startHour, startMinute, endHour, endMinute) },
                            enabled = sdQueryState !is SdQueryState.Loading,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("sd_query_cloud_button")
                        ) {
                            Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Query Cloud List")
                        }
                    }
                }
            }
        }

        // Download progress / resume card sits directly below the pull card
        if (activeJob != null && activeJob.status != SdDownloadStatus.IDLE) {
            item {
                SdDownloadProgressCard(
                    state = sdDownloadUiState,
                    onPause = onPauseDownload,
                    onForceStop = onForceStopDownload,
                    onResume = onResumeDownload,
                    onDiscard = onDiscardDownload,
                    onDismissCompleted = onDismissCompletedDownload
                )
            }
        }

        // Info note on encrypted Cloud SD segments
        item {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.padding(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = "Info",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Cloud API (/queryLocalRecords) lists SD card segments remotely, while direct download of encrypted SD segments requires Local RTSP playback on your LAN.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        // Cloud Record Listing Results
        when (sdQueryState) {
            SdQueryState.Idle -> Unit
            SdQueryState.Loading -> {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Querying /queryLocalRecords...", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            is SdQueryState.Error -> {
                item {
                    FeedbackBanner(state = ActionFeedbackState.Error(sdQueryState.message))
                }
            }
            is SdQueryState.Success -> {
                item {
                    Text(
                        text = "Camera SD Segments (${sdQueryState.segments.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                if (sdQueryState.segments.isEmpty()) {
                    item {
                        Text(
                            text = "No SD card recordings found in this range.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(sdQueryState.segments, key = { it.recordId }) { segment ->
                        SdSegmentCard(
                            segment = segment,
                            onUseRange = {
                                val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
                                runCatching {
                                    val b = LocalDateTime.parse(segment.beginTime, fmt)
                                    val e = LocalDateTime.parse(segment.endTime, fmt)
                                    selectedDate = b.toLocalDate()
                                    startHour = b.hour
                                    startMinute = b.minute
                                    endHour = e.hour
                                    endMinute = e.minute
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SdSegmentCard(
    segment: SdRecordSegment,
    onUseRange: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), MaterialTheme.shapes.medium)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = segment.beginTime,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "to ${segment.endTime}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPillBadge(
                        text = segment.type,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    if (segment.sizeKb > 0) {
                        StatusPillBadge(
                            text = "${segment.sizeKb} KB",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onUseRange,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("use_sd_segment_${segment.recordId}")
            ) {
                Text("Select")
            }
        }
    }
}
