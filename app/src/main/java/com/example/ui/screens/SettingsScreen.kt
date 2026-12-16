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
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.example.model.QuotaAndAiState
import com.example.ui.ActionFeedbackState
import com.example.ui.components.FeedbackBanner
import com.example.ui.components.QuotaProgressCard

@Composable
fun SettingsScreen(
    cameraSettings: CameraSettings,
    quotaState: QuotaAndAiState,
    feedbackState: ActionFeedbackState,
    onSaveSettings: (CameraSettings) -> Unit,
    onTestRtsp: (CameraSettings) -> Unit,
    onTestCloudAuth: (CameraSettings) -> Unit,
    onResetQuota: () -> Unit,
    onResetTier1Cooldown: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ip by remember { mutableStateOf(cameraSettings.cameraIp) }
    var portText by remember { mutableStateOf(cameraSettings.rtspPort.toString()) }
    var safetyCode by remember { mutableStateOf(cameraSettings.safetyCode) }
    var subtype by remember { mutableIntStateOf(cameraSettings.streamSubtype) }

    var apiHost by remember { mutableStateOf(cameraSettings.apiHost) }
    var appId by remember { mutableStateOf(cameraSettings.appId) }
    var appSecret by remember { mutableStateOf(cameraSettings.appSecret) }
    var deviceId by remember { mutableStateOf(cameraSettings.deviceId) }
    var channelId by remember { mutableStateOf(cameraSettings.channelId) }
    var cloudStreamId by remember { mutableIntStateOf(cameraSettings.cloudStreamId) }

    var showSafetyCode by remember { mutableStateOf(false) }
    var showAppSecret by remember { mutableStateOf(false) }

    LaunchedEffect(cameraSettings) {
        ip = cameraSettings.cameraIp
        portText = cameraSettings.rtspPort.toString()
        safetyCode = cameraSettings.safetyCode
        subtype = cameraSettings.streamSubtype
        apiHost = cameraSettings.apiHost
        appId = cameraSettings.appId
        appSecret = cameraSettings.appSecret
        deviceId = cameraSettings.deviceId
        channelId = cameraSettings.channelId
        cloudStreamId = cameraSettings.cloudStreamId
    }

    fun buildDraft(): CameraSettings = cameraSettings.copy(
        cameraIp = ip.trim(),
        rtspPort = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 554,
        safetyCode = safetyCode,
        streamSubtype = subtype,
        apiHost = apiHost.trim().ifBlank { "https://openapi-sg.easy4ip.com/openapi" },
        appId = appId.trim(),
        appSecret = appSecret.trim(),
        deviceId = deviceId.trim(),
        channelId = channelId.trim().ifBlank { "0" },
        cloudStreamId = cloudStreamId
    )

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            FeedbackBanner(state = feedbackState)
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
                    OutlinedTextField(
                        value = safetyCode,
                        onValueChange = { safetyCode = it },
                        label = { Text("Safety Code / Password") },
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
                            .fillMaxWidth()
                            .testTag("settings_safety_code_input")
                    )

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
                    OutlinedButton(
                        onClick = {
                            val draft = buildDraft()
                            onSaveSettings(draft)
                            onTestRtsp(draft)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("test_rtsp_button")
                    ) {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Test Local RTSP Socket")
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_api_host_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = appId,
                        onValueChange = { appId = it },
                        label = { Text("AppId") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_app_id_input")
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_app_secret_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = deviceId,
                            onValueChange = { deviceId = it },
                            label = { Text("Device Serial (deviceId)") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(2f)
                                .testTag("settings_device_id_input")
                        )
                        OutlinedTextField(
                            value = channelId,
                            onValueChange = { channelId = it },
                            label = { Text("Channel") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_channel_id_input")
                        )
                    }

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

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { onTestCloudAuth(buildDraft()) },
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("test_cloud_auth_button")
                        ) {
                            Text("Test Auth")
                        }
                        OutlinedButton(
                            onClick = onResetQuota,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("reset_quota_button")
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

        // Hybrid AI Info & Save CTA
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Hybrid AI & MediaStore Info", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tier 1 uses Gemini 4 Hydrogen via keyless Firebase AI Logic (authenticated automatically via App Check). " +
                            "Tier 2 falls back seamlessly to on-device ML Kit Pose Detection (inFrameLikelihood >= 0.6).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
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
                Text("Save Configuration")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
