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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.media.ClipCaptureEngine
import com.example.model.CameraSettings
import com.example.model.PhotosSyncConfig
import com.example.model.QuotaAndAiState
import com.example.ui.ActionFeedbackState
import com.example.ui.components.FeedbackBanner
import com.example.ui.components.PhotosSyncSettingsCard
import com.example.ui.components.QuotaProgressCard
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    cameraSettings: CameraSettings,
    photosSyncConfig: PhotosSyncConfig,
    photosAuthorized: Boolean,
    quotaState: QuotaAndAiState,
    feedbackState: ActionFeedbackState,
    rtspTestFeedback: ActionFeedbackState,
    photosFeedback: ActionFeedbackState,
    onSaveSettings: (CameraSettings) -> Unit,
    onTestRtsp: (CameraSettings) -> Unit,
    onTestCloudAuth: (CameraSettings) -> Unit,
    onResetQuota: () -> Unit,
    onResetTier1Cooldown: () -> Unit,
    onAuthorizePhotos: () -> Unit,
    onUpdatePhotosConfig: ((PhotosSyncConfig) -> PhotosSyncConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    var ip by remember { mutableStateOf(cameraSettings.cameraIp) }
    var portText by remember { mutableStateOf(cameraSettings.rtspPort.toString()) }
    var rtspUser by remember { mutableStateOf(cameraSettings.rtspUsername) }
    var safetyCode by remember { mutableStateOf(cameraSettings.safetyCode) }
    var subtype by remember { mutableIntStateOf(cameraSettings.streamSubtype) }
    var forceRtpTcp by remember { mutableStateOf(cameraSettings.forceRtpTcp) }
    var rtspTimeoutSec by remember { mutableIntStateOf(cameraSettings.rtspTimeoutSec) }

    var dcimSubfolder by remember { mutableStateOf(cameraSettings.dcimSubfolder) }
    var livePrefix by remember { mutableStateOf(cameraSettings.liveFilePrefix) }
    var autoPrefix by remember { mutableStateOf(cameraSettings.autoFilePrefix) }
    var sdPrefix by remember { mutableStateOf(cameraSettings.sdFilePrefix) }
    var intruderPrefix by remember { mutableStateOf(cameraSettings.intruderFilePrefix) }

    var apiHost by remember { mutableStateOf(cameraSettings.apiHost) }
    var appId by remember { mutableStateOf(cameraSettings.appId) }
    var appSecret by remember { mutableStateOf(cameraSettings.appSecret) }
    var deviceId by remember { mutableStateOf(cameraSettings.deviceId) }
    var channelId by remember { mutableStateOf(cameraSettings.channelId) }
    var cloudStreamId by remember { mutableIntStateOf(cameraSettings.cloudStreamId) }
    var cloudLimitMbText by remember { mutableStateOf(cameraSettings.cloudMonthlyLimitMb.toInt().toString()) }
    var enforceCloudQuotaCap by remember { mutableStateOf(cameraSettings.enforceCloudQuotaCap) }
    var autoDowngradeSdAtPct by remember { mutableIntStateOf(cameraSettings.autoDowngradeSdAtPct) }
    var hlsUrlCacheMinutes by remember { mutableIntStateOf(cameraSettings.hlsUrlCacheMinutes) }

    var showSafetyCode by remember { mutableStateOf(false) }
    var showAppSecret by remember { mutableStateOf(false) }

    LaunchedEffect(cameraSettings) {
        ip = cameraSettings.cameraIp
        portText = cameraSettings.rtspPort.toString()
        rtspUser = cameraSettings.rtspUsername
        safetyCode = cameraSettings.safetyCode
        subtype = cameraSettings.streamSubtype
        forceRtpTcp = cameraSettings.forceRtpTcp
        rtspTimeoutSec = cameraSettings.rtspTimeoutSec
        dcimSubfolder = cameraSettings.dcimSubfolder
        livePrefix = cameraSettings.liveFilePrefix
        autoPrefix = cameraSettings.autoFilePrefix
        sdPrefix = cameraSettings.sdFilePrefix
        intruderPrefix = cameraSettings.intruderFilePrefix
        apiHost = cameraSettings.apiHost
        appId = cameraSettings.appId
        appSecret = cameraSettings.appSecret
        deviceId = cameraSettings.deviceId
        channelId = cameraSettings.channelId
        cloudStreamId = cameraSettings.cloudStreamId
        cloudLimitMbText = cameraSettings.cloudMonthlyLimitMb.toInt().toString()
        enforceCloudQuotaCap = cameraSettings.enforceCloudQuotaCap
        autoDowngradeSdAtPct = cameraSettings.autoDowngradeSdAtPct
        hlsUrlCacheMinutes = cameraSettings.hlsUrlCacheMinutes
    }

    fun buildDraft(): CameraSettings = cameraSettings.copy(
        cameraIp = ip.trim(),
        rtspPort = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 554,
        rtspUsername = rtspUser.trim().ifBlank { "admin" },
        safetyCode = safetyCode,
        streamSubtype = subtype,
        forceRtpTcp = forceRtpTcp,
        rtspTimeoutSec = rtspTimeoutSec.coerceIn(5, 30),
        dcimSubfolder = dcimSubfolder.trim().ifBlank { "ImouClips" },
        liveFilePrefix = livePrefix.trim().ifBlank { "LIVE" },
        autoFilePrefix = autoPrefix.trim().ifBlank { "AUTO" },
        sdFilePrefix = sdPrefix.trim().ifBlank { "SD" },
        intruderFilePrefix = intruderPrefix.trim().ifBlank { "INTRUDER" },
        apiHost = apiHost.trim().ifBlank { "https://openapi-sg.easy4ip.com/openapi" },
        appId = appId.trim(),
        appSecret = appSecret.trim(),
        deviceId = deviceId.trim(),
        channelId = channelId.trim().ifBlank { "0" },
        cloudStreamId = cloudStreamId,
        cloudMonthlyLimitMb = cloudLimitMbText.toDoubleOrNull()?.coerceIn(100.0, 100_000.0) ?: 2048.0,
        enforceCloudQuotaCap = enforceCloudQuotaCap,
        autoDowngradeSdAtPct = autoDowngradeSdAtPct.coerceIn(25, 100),
        hlsUrlCacheMinutes = hlsUrlCacheMinutes.coerceIn(0, 30)
    )

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            FeedbackBanner(state = feedbackState)
        }

        // Google Photos Library API & Post-Upload Cleanup
        item {
            PhotosSyncSettingsCard(
                photosSyncConfig = photosSyncConfig,
                photosAuthorized = photosAuthorized,
                photosFeedback = photosFeedback,
                onAuthorizePhotos = onAuthorizePhotos,
                onUpdatePhotosConfig = onUpdatePhotosConfig
            )
        }

        // Local RTSP Section
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Local RTSP (IPC-A22EP-L)", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = ip,
                            onValueChange = { ip = it },
                            label = { Text("Camera IP") },
                            placeholder = { Text("192.168.1.100") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(2f)
                                .testTag("settings_camera_ip_input")
                        )
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter(Char::isDigit) },
                            label = { Text("Port") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_rtsp_port_input")
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = rtspUser,
                            onValueChange = { rtspUser = it },
                            label = { Text("RTSP User") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_rtsp_user_input")
                        )
                        OutlinedTextField(
                            value = safetyCode,
                            onValueChange = { safetyCode = it },
                            label = { Text("Safety Code") },
                            singleLine = true,
                            visualTransformation = if (showSafetyCode) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showSafetyCode = !showSafetyCode }) {
                                    Icon(
                                        imageVector = if (showSafetyCode) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = "Toggle safety code visibility"
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1.6f)
                                .testTag("settings_safety_code_input")
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Live Capture Subtype", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = subtype == 0,
                            onClick = { subtype = 0 },
                            label = { Text("0 • HD Main") },
                            modifier = Modifier.testTag("settings_subtype_hd_chip")
                        )
                        FilterChip(
                            selected = subtype == 1,
                            onClick = { subtype = 1 },
                            label = { Text("1 • SD Sub") },
                            modifier = Modifier.testTag("settings_subtype_sd_chip")
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Force RTP over TCP", style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "Prevents UDP packet drop on mobile Wi-Fi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = forceRtpTcp,
                            onCheckedChange = { forceRtpTcp = it },
                            modifier = Modifier.testTag("settings_force_rtp_tcp_switch")
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("RTSP Socket Timeout", style = MaterialTheme.typography.labelLarge)
                        Text("${rtspTimeoutSec}s", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = rtspTimeoutSec.toFloat(),
                        onValueChange = { rtspTimeoutSec = it.roundToInt().coerceIn(5, 30) },
                        valueRange = 5f..30f,
                        steps = 4,
                        modifier = Modifier.testTag("settings_rtsp_timeout_slider")
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = ClipCaptureEngine.buildMaskedRtspUrl(buildDraft()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    val isTestingRtsp = rtspTestFeedback is ActionFeedbackState.Working
                    OutlinedButton(
                        onClick = { onTestRtsp(buildDraft()) },
                        enabled = !isTestingRtsp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("test_rtsp_button")
                    ) {
                        if (isTestingRtsp) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier
                                    .size(18.dp)
                                    .testTag("test_rtsp_loader")
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Testing ${ip.trim().ifBlank { "camera" }}:${portText.ifBlank { "554" }}...")
                        } else {
                            Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Save & Test Local RTSP Socket")
                        }
                    }

                    if (rtspTestFeedback !is ActionFeedbackState.Idle) {
                        Spacer(modifier = Modifier.height(10.dp))
                        FeedbackBanner(
                            state = rtspTestFeedback,
                            modifier = Modifier.testTag("rtsp_test_feedback_banner")
                        )
                    }
                }
            }
        }

        // Storage Folder & Filename Prefixes
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Storage Folder & File Naming", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = dcimSubfolder,
                        onValueChange = { dcimSubfolder = it },
                        label = { Text("DCIM Subfolder Name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_dcim_subfolder_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = livePrefix,
                            onValueChange = { livePrefix = it },
                            label = { Text("Live Prefix") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = autoPrefix,
                            onValueChange = { autoPrefix = it },
                            label = { Text("Auto Prefix") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = sdPrefix,
                            onValueChange = { sdPrefix = it },
                            label = { Text("SD Prefix") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = intruderPrefix,
                            onValueChange = { intruderPrefix = it },
                            label = { Text("Intruder Prefix") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Imou Open Platform Cloud API Section
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Imou Open Platform Cloud API", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = apiHost,
                        onValueChange = { apiHost = it },
                        label = { Text("API Host") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_api_host_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = appId,
                        onValueChange = { appId = it },
                        label = { Text("AppId") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_app_id_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = appSecret,
                        onValueChange = { appSecret = it },
                        label = { Text("AppSecret") },
                        singleLine = true,
                        visualTransformation = if (showAppSecret) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showAppSecret = !showAppSecret }) {
                                Icon(
                                    imageVector = if (showAppSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Toggle AppSecret visibility"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("settings_app_secret_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = deviceId,
                            onValueChange = { deviceId = it },
                            label = { Text("Device Serial") },
                            singleLine = true,
                            modifier = Modifier.weight(2f).testTag("settings_device_id_input")
                        )
                        OutlinedTextField(
                            value = channelId,
                            onValueChange = { channelId = it },
                            label = { Text("Ch") },
                            singleLine = true,
                            modifier = Modifier.weight(0.8f).testTag("settings_channel_id_input")
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = cloudLimitMbText,
                        onValueChange = { cloudLimitMbText = it.filter(Char::isDigit) },
                        label = { Text("Monthly Cloud Quota Cap (MB)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("settings_cloud_limit_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Cloud Stream Quality", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = cloudStreamId == 1,
                            onClick = { cloudStreamId = 1 },
                            label = { Text("1 • SD (Save Quota)") },
                            modifier = Modifier.testTag("settings_cloud_sd_chip")
                        )
                        FilterChip(
                            selected = cloudStreamId == 0,
                            onClick = { cloudStreamId = 0 },
                            label = { Text("0 • HD") },
                            modifier = Modifier.testTag("settings_cloud_hd_chip")
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Hard-Stop Cloud at Monthly Cap", style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "Blocks Cloud HLS when 100% MB quota is used to prevent overage.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = enforceCloudQuotaCap,
                            onCheckedChange = { enforceCloudQuotaCap = it },
                            modifier = Modifier.testTag("settings_enforce_quota_cap_switch")
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Auto-Downgrade HD -> SD at Quota", style = MaterialTheme.typography.labelLarge)
                        Text("${autoDowngradeSdAtPct}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = autoDowngradeSdAtPct.toFloat(),
                        onValueChange = { autoDowngradeSdAtPct = ((it / 5f).roundToInt() * 5).coerceIn(25, 100) },
                        valueRange = 25f..100f,
                        steps = 14,
                        modifier = Modifier.testTag("settings_auto_downgrade_sd_slider")
                    )

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("HLS Stream URL Cache TTL", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = if (hlsUrlCacheMinutes == 0) "Off" else "${hlsUrlCacheMinutes}m",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = hlsUrlCacheMinutes.toFloat(),
                        onValueChange = { hlsUrlCacheMinutes = it.roundToInt().coerceIn(0, 30) },
                        valueRange = 0f..30f,
                        steps = 5,
                        modifier = Modifier.testTag("settings_hls_cache_slider")
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { onTestCloudAuth(buildDraft()) },
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("test_cloud_auth_button")
                        ) {
                            Text("Test Auth")
                        }
                        OutlinedButton(
                            onClick = onResetQuota,
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("reset_quota_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reset MB")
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

        item {
            OutlinedButton(
                onClick = onResetTier1Cooldown,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("reset_tier1_cooldown_button")
            ) {
                Text("Re-enable Tier 1 Gemini Cloud Immediately")
            }
        }

        item {
            Button(
                onClick = { onSaveSettings(buildDraft()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("save_settings_button")
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Save All Configuration")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
